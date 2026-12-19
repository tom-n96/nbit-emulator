"""LLVM IR to bare-metal nBit assembly. No host ABI inference."""
import argparse
import re
import subprocess
import sys
import tempfile
from pathlib import Path

from llvmlite import binding as llvm


def check(ok, message):
    if not ok:
        raise ValueError(message)


def layout(bits):
    check(16 <= bits <= 65528 and bits % 8 == 0,
          "word width must be a multiple of 8 from 16 to 65528")
    # Byte-aligned scalar ABI, including non-power-of-two word sizes.
    widths = sorted({8, 16, 32, 64, bits})
    return f"E-p:{bits}:8-" + "-".join(f"i{w}:8" for w in widths)


def symbol(name):
    return "C_" + name.encode().hex().upper()


class Backend:
    def __init__(self, bits, native=False):
        self.layout = layout(bits)
        self.native = native
        if native:
            check(bits == 128, "native128 objects require 128-bit words")
            self.layout = "E-p:128:128-i64:64-i128:128-n32:128-S128"
        self.bits = bits
        self.word = bits // 8
        self.lines = [f"; nbit-word {bits}"]
        self.emit = self.lines.extend
        self.serial = 0

    def label(self):
        self.serial += 1
        return f"L{self.serial}"

    def width(self, ty):
        if str(ty) == "ptr":
            return self.bits
        m = re.fullmatch(r"i([0-9]+)", str(ty))
        check(m and int(m[1]) <= self.bits, f"unsupported type {ty} on nbit{self.bits}")
        return int(m[1])

    def source(self, v):
        if self.native and v.value_kind.name in ("global_variable", "function"):
            return "#" + symbol(v.name)
        if v.value_kind.name == "constant_int":
            return "#" + hex(v.get_constant_value())
        if v.value_kind.name == "constant_pointer_null":
            return "#0"
        if self.native and v.value_kind.name == "constant_expr":
            m = re.fullmatch(r"ptr inttoptr \(i128 (-?[0-9]+) to ptr\)", str(v))
            if m:
                return "#" + hex(int(m[1]) % (1 << self.bits))
        check(v in self.slots, f"unsupported operand {v}")
        return self.slots[v]

    def load(self, v, reg=4, signed=False):
        n = self.width(v.type)
        if self.native and v.value_kind.name == "constant_expr":
            gep = re.fullmatch(r"ptr getelementptr (?:(?:inbounds|nuw|nusw) )*"
                               r"\(i8, ptr @([\w.$]+), i128 (-?\d+)\)", str(v))
            if gep:
                self.emit([f"mov #{symbol(gep[1])},r{reg}", f"add #{gep[2]},r{reg}"])
                return
        self.emit([f"mov {self.source(v)},r{reg}"])
        if signed and n < self.bits:
            sign = hex(1 << (n - 1))
            self.emit([f"xor #{sign},r{reg}", f"sub #{sign},r{reg}"])

    def save(self, ins):
        n = self.width(ins.type)
        if n < self.bits:
            self.emit([f"and #{hex((1 << n) - 1)},r4"])
        self.emit([f"mov r4,{self.slots[ins]}"])

    def edge(self, src, dst):
        # Phi assignments are simultaneous, even on loop back edges.
        copies = []
        for phi in self.phis[dst]:
            value = dict(zip(phi.incoming_blocks, phi.operands))[src]
            self.load(value)
            self.emit(["push r4"])
            copies.append(self.slots[phi])
        for slot in reversed(copies):
            self.emit([f"pop {slot}"])
        self.emit([f"mov #{self.blocks[dst]},r2"])

    def memory(self, ty):
        n = self.width(ty)
        if self.native and n == 1:
            return "b"
        if n == self.bits:
            return "m"
        check(n in (8, 16, 32, 64), f"unsupported memory width {n}")
        return {8:"b", 16:"w", 32:"d", 64:"q"}[n]

    def instruction(self, block, i):
        op, a = i.opcode, list(i.operands)
        if op == "phi":
            return
        if self.native and op == "unreachable":
            # Fail closed if a noreturn function unexpectedly comes back.
            self.emit(["clr r4", "halt"])
            return
        if op == "ret":
            if a:
                self.load(a[0])
            self.emit(["mov r15,r0", f"add #{self.frame},r0", "pop r15", "ret"])
            return
        if op == "br":
            if len(a) == 1:
                self.edge(block, a[0])
            else:
                # LLVM's operand order is condition, false, true.
                self.load(a[0])
                false = self.label()
                yes = self.label()
                self.emit([f"mov #{false},r8", "cmp r3,r4", f"jnz {yes}", "mov r8,r2", yes + ":"])
                self.edge(block, a[2])
                self.emit([false + ":"])
                self.edge(block, a[1])
            return
        if op == "alloca":
            self.emit(["mov r15,r4", f"add #{self.objects[i]},r4"])
        elif op == "getelementptr":
            m = re.search(r"getelementptr (?:(?:inbounds|nuw|nusw) )*(i[0-9]+|ptr),", str(i))
            if self.native and len(a) == 3 and a[1].value_kind.name == "constant_int" and a[1].get_constant_value() == 0:
                m = re.search(r"getelementptr (?:(?:inbounds|nuw|nusw) )*\[\d+ x (i[0-9]+|ptr)\],", str(i))
                a = [a[0], a[2]]
            check(m and len(a) == 2, f"expected scalar GEP: {i}")
            scale = self.width(m[1])
            check(scale % 8 == 0, "GEP requires byte-sized elements")
            self.load(a[1], signed=True)
            self.emit([f"mov #{scale//8},r5", "call #MUL"])
            self.load(a[0], 5)
            self.emit(["add r5,r4"])
        elif op in ("store", "load"):
            check(" atomic " not in str(i), "atomic access unsupported")
            if op == "store":
                self.load(a[0])
                self.load(a[1], 5)
                self.emit([f"mov.{self.memory(a[0].type)} r4,0(r5)"])
                return
            self.load(a[0])
            self.emit([f"mov.{self.memory(i.type)} @r4,r4"])
        elif op == "call":
            if a[-1].name.startswith(("llvm.lifetime.start.", "llvm.lifetime.end.")):
                return
            check(a[-1] in self.functions and len(a) <= 5, f"unsupported call {i}")
            signature = self.definitions[a[-1]].global_value_type
            fixed = list(signature.get_function_parameters())
            actual = [v.type for v in a[:-1]]
            if self.native and signature.is_function_vararg:
                # All supported scalar parameters occupy one register each.
                check(len(actual) >= len(fixed), f"missing fixed arguments: {i}")
                actual = actual[:len(fixed)]
            check(actual == fixed
                  and i.type == signature.get_function_return(), f"incompatible call {i}")
            for reg, arg in enumerate(a[:-1], 4):
                self.load(arg, reg)
            self.emit([f"call #{self.functions[a[-1]]}"])
            if str(i.type) == "void":
                return
        elif op in ("ptrtoint", "inttoptr", "trunc", "zext", "sext"):
            self.load(a[0], signed=op == "sext")
        elif op == "select":
            self.load(a[0], 6)
            self.load(a[1])
            self.load(a[2], 5)
            end = self.label()
            self.emit(["cmp r3,r6", f"jnz {end}", "mov r5,r4", end + ":"])
        elif op == "icmp":
            pred = re.search(r"icmp (\w+) ", str(i))[1]
            self.load(a[0], signed=pred.startswith("s"))
            self.load(a[1], 5, pred.startswith("s"))
            test = pred[-2:]
            jump = {"eq":"jz", "ne":"jnz", "lt":"jl", "gt":"jl", "ge":"jge", "le":"jge"}[test]
            if pred.startswith("u"):
                jump = {"jl":"jnc", "jge":"jc"}[jump]
            done = self.label()
            self.emit(["mov.b #1,r6", "cmp r4,r5" if test in ("gt","le") else "cmp r5,r4",
                       f"{jump} {done}", "clr r6", done + ":", "mov r6,r4"])
        elif op in ("add", "sub", "and", "or", "xor", "mul", "shl", "lshr", "ashr"):
            self.load(a[0], signed=op == "ashr")
            self.load(a[1], 5)
            if op == "mul":
                self.emit(["call #MUL"])
            elif op in ("shl", "lshr", "ashr"):
                top, done = self.label(), self.label()
                self.emit([top + ":", "cmp r3,r5", f"jz {done}"])
                self.emit({"shl":["rla r4"], "ashr":["rra r4"], "lshr":["clrc","rrc r4"]}[op])
                self.emit(["sub.b #1,r5", f"jmp {top}", done + ":"])
            else:
                self.emit([("bis" if op == "or" else op) + " r5,r4"])
        else:
            raise ValueError(f"unsupported LLVM instruction: {i}")
        self.save(i)

    def function(self, fn):
        args = list(fn.arguments)
        check(len(args) <= 4 and not fn.global_value_type.is_function_vararg,
              "only fixed signatures with up to four arguments are supported")
        self.blocks = {b:self.label() for b in fn.blocks}
        self.phis = {b:[i for i in b.instructions if i.opcode == "phi"] for b in self.blocks}
        code = [i for b in self.blocks for i in b.instructions]
        values = args + [i for i in code if str(i.type) != "void"]
        self.slots = {v:f"{n*self.word}(r15)" for n,v in enumerate(values)}
        self.frame = len(values)*self.word
        self.objects = {}
        for v in values:
            self.width(v.type)
        for i in code:
            if i.opcode != "alloca":
                continue
            m = re.search(r"alloca (?:\[([0-9]+) x (i[0-9]+|ptr)\]|(i[0-9]+|ptr)),", str(i))
            count = next(i.operands)
            alignment = re.search(r"align ([0-9]+)", str(i))
            check(m and count.value_kind.name == "constant_int" and alignment and
                  int(alignment[1]) <= (16 if self.native else 1), f"unsupported alloca alignment: {i}")
            if self.native:
                self.frame = (self.frame + 15) & -16
            n = self.width(m[2] or m[3])
            check(n % 8 == 0, "alloca requires byte-sized elements")
            self.objects[i] = self.frame
            self.frame += (n//8)*int(m[1] or 1)*count.get_constant_value()
        if self.native:
            self.frame = (self.frame + 15) & -16
        check(self.frame < (1 << (self.bits-2)), "stack frame too large")
        self.emit([self.functions[fn] + ":", "push r15", f"sub #{self.frame},r0", "mov r0,r15"])
        for reg, v in enumerate(args, 4):
            self.emit([f"mov r{reg},{self.slots[v]}"])
        for block, name in self.blocks.items():
            self.emit([name + ":"])
            for i in block.instructions:
                self.instruction(block, i)

    def global_data(self, g):
        check(g.linkage.name in ("external", "internal", "private"), f"unsupported linkage @{g.name}")
        if g.is_declaration:
            return
        line = str(g)
        # Flat early images retain init data for their entire lifetime.
        line = re.sub(r', section "\.(?:init\.(?:rodata|data)|data\.\.ro_after_init)"(?=,|$)', '', line)
        check(" section " not in line and "thread_local" not in line and "addrspace(" not in line,
              f"unsupported data placement @{g.name}")
        self.emit([".align32" if ", align 32" in line else ".align16"])
        if g.linkage.name == "external":
            self.emit([".global " + symbol(g.name)])
        self.emit([symbol(g.name) + ":"])
        m = re.search(r' (?:constant|global) (.+?)(?:, align (\d+))?$', line)
        check(m and int(m[2] or 1) <= 32, f"unsupported global @{g.name}")
        data = m[1]
        string = re.fullmatch(r'\[(\d+) x i8\] c"(.*)"', data)
        pointers = re.fullmatch(r'\[(\d+) x ptr\] \[(.*)\]', data)
        scalar = re.fullmatch(r'(ptr|i8|i16|i32|i64|i128) (null|-?\d+)', data)
        if data.endswith(" zeroinitializer"):
            size = self.target_data.get_abi_size(g.global_value_type)
            check(0 < size <= 1 << 24, f"unsupported zero fill @{g.name}")
            self.emit([f".zero {size}"])
        elif data in ("i1 false", "i1 true"):
            self.emit([".scalar 8 " + ("1" if data == "i1 true" else "0")])
        elif string:
            tokens = re.findall(r'\\[0-9A-Fa-f]{2}|\\\\|[^\\]', string[2])
            check(''.join(tokens) == string[2] and len(tokens) == int(string[1]), "invalid byte array")
            for t in tokens:
                value = int(t[1:], 16) if len(t) == 3 else ord(t[0])
                self.emit([f".scalar 8 {value}"])
        elif pointers:
            items = pointers[2].split(", ")
            check(len(items) == int(pointers[1]), "invalid pointer array")
            for item in items:
                target = re.fullmatch(r'ptr @([\w.$]+)', item)
                check(target, f"unsupported relocation {item}")
                self.emit([".scalar 128 " + symbol(target[1])])
        elif scalar:
            value = 0 if scalar[2] == "null" else int(scalar[2])
            self.emit([f".scalar {self.width(scalar[1])} {value}"])
        else:
            raise ValueError(f"unsupported initializer @{g.name}: {data[:100]}")

    def compile(self, text, optimize=False):
        text = text.replace("@BITS@", str(self.bits))
        with llvm.parse_assembly(text) as module:
            if self.native:
                check(module.triple == "nbit-unknown-none" and module.data_layout == self.layout,
                      "native objects require nBit Clang IR")
            check(not module.data_layout or module.data_layout == self.layout,
                  f"incompatible data layout, expected {self.layout}")
            check(module.triple in ("", "unknown-unknown-unknown", "nbit-unknown-none"),
                  "foreign target triple, supply target-neutral IR")
            module.data_layout = self.layout
            module.verify()
            if optimize:
                # Target-independent IR passes, with no host TargetMachine.
                passes = llvm.create_new_module_pass_manager()
                if self.native:
                    passes.add_always_inliner_pass()
                    passes.add_sroa_pass()
                    passes.add_global_dead_code_eliminate_pass()
                passes.add_instruction_combine_pass()
                passes.add_simplify_cfg_pass()
                passes.run(module, llvm.create_pass_builder(None, llvm.create_pipeline_tuning_options()))
                module.verify()
            self.target_data = llvm.create_target_data(self.layout)
            for g in module.global_variables:
                check(self.native, "global data unsupported")
                self.global_data(g)
            if self.native:
                self.functions = {}
                for f in module.functions:
                    if f.name.startswith("llvm."):
                        continue
                    check(f.linkage.name in ("external", "internal", "private"),
                          f"unsupported linkage on {f.name}")
                    label = symbol(f.name)
                    self.functions[f] = label
                    if not f.is_declaration and f.linkage.name == "external":
                        self.emit([".global " + label])
            else:
                self.functions = {f:self.label() for f in module.functions if not f.is_declaration}
                main = module.get_function("main")
                check(main in self.functions and not list(main.arguments) and
                      str(main.global_value_type.get_function_return()) != "void", "expected scalar main()")
                self.emit([f"call #{self.functions[main]}", "stop"])
            self.definitions = {fn:fn for fn in self.functions}
            for f in self.functions:
                if not f.is_declaration:
                    self.function(f)
            self.emit(["MUL:", "clr r6", "MLOOP:", "cmp r3,r5", "jz MDONE",
                       "clrc", "rrc r5", "jnc MSKIP", "add r4,r6", "MSKIP:",
                       "rla r4", "jmp MLOOP", "MDONE:", "mov r6,r4", "ret"])
        return "\n".join(self.lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path, nargs="?")
    parser.add_argument("--bits", required=True, type=int)
    parser.add_argument("-o", type=Path)
    parser.add_argument("-O", action="store_true", help="run LLVM InstCombine and SimplifyCFG")
    parser.add_argument("--native-object", action="store_true", help="emit relocatable native128 assembly")
    parser.add_argument("--run", action="store_true")
    parser.add_argument("--print-layout", action="store_true")
    args = parser.parse_args()
    try:
        backend = Backend(args.bits, args.native_object)
        if args.native_object and args.run:
            parser.error("link native objects before running")
        if args.print_layout:
            print(backend.layout)
            return
        if not args.input:
            parser.error("missing .ll or .ll.in file")
        result = backend.compile(args.input.read_text(), args.O)
        if args.o:
            args.o.write_text(result)
        if args.run:
            jar = Path(__file__).resolve().parents[1] / "nbit.jar"
            with tempfile.TemporaryDirectory() as d:
                source = Path(d) / "program.vasm"
                source.write_text(result)
                subprocess.run(["java", "-jar", jar, "word-run", source], check=True)
        elif not args.o:
            print(result, end="")
    except (ValueError, RuntimeError, KeyError, OSError, subprocess.CalledProcessError) as e:
        parser.error(str(e))


if __name__ == "__main__":
    main()

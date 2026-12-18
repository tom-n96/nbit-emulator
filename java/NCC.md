# ncc — nBit C compiler

ncc compiles a freestanding integer subset of C to nBit assembly. The existing assembler then emits the emulator's textual machine code. Programs run on the emulated CPU, with ordinary instructions implementing multiplication, division and shifts.

## Quick start

From this directory with JDK 17 or newer, build and run the tests, then try the examples.

```sh
sh build.sh
./ncc examples/fibonacci.c --run
./ncc examples/factorial.c --bits 128 --run
./ncc examples/factorial.c --bits 128 -o factorial.vasm
./ncc examples/factorial.c --bits 128 -o factorial.vbin
java -jar nbit.jar run factorial.vbin 128
```

Use `java -jar nbit.jar ncc` in place of `./ncc` on Windows. Omit both `--run` and `-o` to print assembly. Output paths must be new. Use `--engine gate|optimized|lookahead|native` to select execution mode and `--limit N` to change the default million-instruction limit. The defaults are 64 bits and optimized execution. Keep the CPU width the same when assembling or running generated code. The final unsigned register value is printed as a decimal. Signed negative results appear in two's complement.

Fibonacci returns 55. The factorial example returns 265252859812191058636308480000000 at 128 bits. At 64 bits it wraps.

In Eclipse run Main.java, open a .c file, select the target width and use **Compile / Reset**. The middle tabs show generated assembly and machine code. **Step** advances one CPU instruction, including compiler-generated setup. **Run** stops after main returns. Inspect R4 for the result. You can also select **C (ncc)** to type a program into the editor.

## Supported language

* One translation unit with an argument-free main. Named parameters, functions defined in any order, recursion and void functions are supported.
* Block-scoped local variables, initialization, return, if/else, while, for, break and continue.
* Integer arithmetic, bitwise operators, comparisons, short-circuit logic, shifts, casts, assignments including compound forms, prefix and postfix increment/decrement.
* Decimal, binary, octal and hexadecimal integer literals, common U/L suffixes and both C comment styles.
* Signed and unsigned char (8), short (16), int (32 or CPU width if smaller), long and long long (64). Plain char is signed. Types wider than a register are rejected.
* nint and nuint use the entire register. Signed and unsigned _BitInt(N) support widths up to the register width. This dialect promotes narrow integers including _BitInt to int for arithmetic. Values are truncated and sign- or zero-extended at conversions. Signed arithmetic wraps. Signed right shift is arithmetic.

This initial dialect excludes preprocessing, headers, prototypes, globals, pointers, arrays, strings, floating point, aggregate types, variadic arguments and libc. It has no runtime checks for stack exhaustion, division by zero, or invalid shifts. Avoid those cases. Deep recursion and very wide stack slots can exhaust memory. This is not a conforming ISO C implementation.

## Implementation and ABI

[Ncc.java](src/Ncc.java) tokenizes input, collects signatures, resolves scopes and creates a typed intermediate tree. [NccBackend.java](src/NccBackend.java) emits assembly and only the runtime helpers used by the program. Simple right operands load directly into R5. More complex expressions spill live values to the stack. Conditional branches skip a short absolute transfer to avoid the 511-byte relative jump limit.

| Register | Role |
| --- | --- |
| R0–R3 | SP, status, PC, zero |
| R4 | First argument and result |
| R5–R7 | Arguments two through four |
| R8–R11 | Caller-saved temporaries |
| R12–R14 | Preserved |
| R15 | Saved frame pointer |

Arguments are evaluated right to left. Extra arguments occupy full-width stack slots in argument order above the return PC. The caller removes these after return. Every local occupies one full-width slot. Frames grow downward from the emulator's initial stack pointer. _start calls main and executes STOP. Non-void functions falling through return zero.

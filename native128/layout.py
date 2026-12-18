"""Emit Kbuild offset markers for the v6.12 device table declarations.

Use host C only as a record-layout calculator. Represent each nBit word or
pointer by a 16-byte aligned 128-bit field. Never execute a kernel function.
"""
import re
import subprocess
import sys
from pathlib import Path

src = Path(sys.argv[1]).read_text()
def extract(pattern):
    match=re.search(pattern,src,re.S)
    if not match:
        raise ValueError('Missing declaration '+pattern)
    return match.group()+'\n'

if sys.argv[2].endswith("bounds.s"):
    records = extract(r'enum pageflags \{.*?\};') + extract(r'enum zone_type \{.*?\};')
    records += extract(r'typedef struct \{[^{}]*\} arch_spinlock_t;')
    records += extract(r'typedef struct raw_spinlock \{.*?\} raw_spinlock_t;')
    records += extract(r'typedef struct spinlock \{.*?\} spinlock_t;')
elif sys.argv[2].endswith('asm-offsets.s'):
    records = extract(r'struct user_regs_struct \{.*?\};')
else:
    start = src.index('typedef unsigned long kernel_ulong_t;')
    end = src.index('int main(void)', start)
    records = src[start:end]
end=src.index("int main(void)")
records = re.sub(r'\bunsigned long\b', 'nbit_word', records)
records = re.sub(r'int\s*\(\*(\w+)\)\(const struct dmi_system_id \*\)', r'nbit_word \1', records)
records = re.sub(r'(?:const\s+)?(?:char|void)\s*\*\s*(\w+)', r'nbit_word \1', records)
if '*' in records or re.search(r'\blong\b', records):
    raise ValueError("Unsupported pointer or word declaration")
header = """
typedef unsigned __int128 nbit_word __attribute__((aligned(16)));
typedef unsigned char __u8;
typedef unsigned short __u16;
typedef unsigned int __u32;
typedef struct { __u8 b[16]; } uuid_t, guid_t, uuid_le;
_Static_assert(sizeof(nbit_word)==16 && _Alignof(nbit_word)==16, "word");
_Static_assert(sizeof(int)==4 && sizeof(short)==2, "ABI");
"""
tests = """
_Static_assert(__builtin_offsetof(struct pci_device_id,driver_data)==32,"word alignment");
_Static_assert(__builtin_offsetof(struct of_device_id,data)==192,"pointer alignment");
_Static_assert(sizeof(struct of_device_id)==208,"pointer size");
"""
if not sys.argv[2].endswith("devicetable-offsets.s"):
    tests = ""
# Emit constant initializers. The compiler's LLVM IR provides the exact offsets
# without executing a generated program or depending on host assembly syntax.
markers = []
for line in src[end:].splitlines():
    if 'asm volatile' not in line:
        continue
    match = re.search(r'"(\w+)" .*"i" \(([\w()\[\], ]+)\)\);', line)
    if not match:
        raise ValueError("Unknown Kbuild marker: " + line)
    markers.append('const unsigned int '+match[1]+' = '+match[2]+';')
if not markers:
    raise ValueError('No device-table offsets')
ir = subprocess.run(['clang','-S','-emit-llvm','-x','c','-o','-','-'],
    text=True,input=header+records+tests+'\n'.join(markers),capture_output=True)
if ir.returncode:
    sys.exit(ir.stderr)
values = re.findall(r'^@(\w+) = .*constant i32 (\d+),',ir.stdout,re.M)
if len(values)!=len(markers):
    raise ValueError("Missing offset markers")
Path(sys.argv[2]).write_text(''.join(f'.ascii "->{key} {value} nbit"\n' for key,value in values))

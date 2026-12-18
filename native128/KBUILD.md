# Linux 6.12 on nBit

This experimental single-core NOMMU configuration uses 128-bit physical addresses and pointers. Linux does not reach start_kernel yet. The two runnable images below have standalone entry points.

## Reproduce from the repository root

Use JDK 17+, Bash, Git, curl, shasum, Python 3, Clang, a host C compiler, GNU make 4.x, flex, bison and bc. Tested on Apple Silicon with GNU make 4.4.1. Use a directory without spaces. Installation modifies a disposable source tree in place.

```sh
set -e
sh build.sh
scratch=$(mktemp -d)
tree="$scratch/linux-6.12"
curl -fL https://cdn.kernel.org/pub/linux/kernel/v6.x/linux-6.12.tar.xz -o "$scratch/linux.tar.xz"
echo "b1a2562be56e42afb3f8489d4c2a7ac472ac23098f1ef1c1e40da601f54625eb  $scratch/linux.tar.xz" | shasum -a 256 -c -
tar -xf "$scratch/linux.tar.xz" -C "$scratch"
if [ "$(uname)" = Darwin ]; then
    export MAKE="$(command -v gmake)"
    export NBIT_ELF_H="$scratch/elf.h"
    curl -fsSL 'https://git.musl-libc.org/cgit/musl/plain/include/elf.h?h=v1.2.5' -o "$NBIT_ELF_H"
    echo "ebfb1791bae850a20dbd4ede3908365d63a38c3677f89397d36ea5a706ec6f4a  $NBIT_ELF_H" | shasum -a 256 -c -
fi
native128/kbuild.sh "$tree" install
native128/kbuild.sh "$tree" abi
native128/kbuild.sh "$tree" math
```

Set MAKE to the absolute GNU make executable if installed under another name. Reinstall into a fresh tree after changing the overlay or compiler to avoid stale objects.

* **abi** runs nbit_defconfig and prepare, builds the port's kernel ABI probe using Linux headers, links the interrupt flag routines and checks R4 for 0x8000000000000000000000000000002a.
* **math** builds upstream lib/math/int_sqrt.c through Kbuild with the patched Linux headers. A separate translation unit dereferences a stack pointer with bit 127 set. The caller tests small inputs and verifies the square root of the maximum unsigned long is 18446744073709551615. The scripts print the image directories under build/.

## Full kernel build

```sh
native128/kbuild.sh "$tree" vmlinux
```

This currently fails compiling init/main.o at the function pointer declaration `extern long (*panic_blink)(int state);` in the preprocessed source. To isolate that step use init/main.o as the target. nbit-cc uses host preprocessing and ncc for guest instructions. It accepts a subset of Kbuild flags and ignores several warning and optimization options. layout.py uses host Clang to estimate selected layout constants with 128-bit substitutes. These estimates need validation against a complete target compiler.

The compiler lacks general global storage, aggregate layout and operations, function pointers, GNU C extensions and inline assembly. The linker handles individual code objects, with ELF64 section offsets and custom 128-bit relocations. Kernel data sections, archives, linker scripts and final image construction remain open. The head.vasm entry references start_kernel and still needs wiring into the final link. Linux needs architecture setup, exception handling, context switches, memory initialization, clock and interrupt drivers, system calls and an initial userspace. The emulator's fifteen-level page walker is separate from the NOMMU port.

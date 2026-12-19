# Linux 6.12 on nBit

This experimental single-core NOMMU configuration uses 128-bit physical addresses and pointers. Linux does not reach start_kernel yet. All six test images use standalone entry points. The init test executes code selected from Kbuild objects and prints the Linux version string on the guest UART.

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
    # Supply an archiver with thin archive support. With LLVM installed,
    # export NBIT_AR=/absolute/path/to/llvm-ar instead of using Zig.
    python3 -m pip install --target "$scratch/ar-tools" ziglang==0.14.1
    export NBIT_ZIG="$scratch/ar-tools/ziglang/zig"
    export ZIG_GLOBAL_CACHE_DIR="$scratch/zig-cache"
    export MAKE="$(command -v gmake)"
    export NBIT_ELF_H="$scratch/elf.h"
    curl -fsSL 'https://git.musl-libc.org/cgit/musl/plain/include/elf.h?h=v1.2.5' -o "$NBIT_ELF_H"
    echo "ebfb1791bae850a20dbd4ede3908365d63a38c3677f89397d36ea5a706ec6f4a  $NBIT_ELF_H" | shasum -a 256 -c -
fi
native128/kbuild.sh "$tree" install
native128/kbuild.sh "$tree" abi
native128/kbuild.sh "$tree" timer
native128/kbuild.sh "$tree" math
native128/kbuild.sh "$tree" console
native128/kbuild.sh "$tree" setup
native128/kbuild.sh "$tree" init
```

Set MAKE to the absolute GNU make executable if installed under another name. Reinstall into a fresh tree after changing the overlay or kernel patch. Kbuild tracks compiler changes using a hash of nbit.jar.

* **abi** runs nbit_defconfig and prepare, builds the port's kernel ABI probe using Linux headers, tests flat page conversion at bit 127, links the interrupt flag routines and checks R4 for 0x8000000000000000000000000000002a.
* **math** builds upstream lib/math/gcd.c and lib/math/int_sqrt.c through Kbuild with the patched Linux headers. A separate translation unit dereferences a stack pointer with bit 127 set. The caller tests small inputs and verifies the square root of the maximum unsigned long is 18446744073709551615. The scripts print the image directories under build/.
* **timer** checks interrupt delivery, callback registration and removal over three ticks.
* **console** links the Linux character classification table and checks the UART transcript.
* **setup** exercises early parameter registration, ordered initcalls, a self-referential completion and a 16-byte round trip through the flat-memory user access routines. These routines assume accessible buffers and lack fault recovery.
* **init** builds init/built-in.a including main.o, version.o, do_mounts.o, noinitramfs.o and init_task.o. The extract128 tool selects cmdline_has_extra_options and linux_banner with their local dependencies from main.o and version.o. The guest verifies the default empty state and prints the banner. The test excludes start_kernel and its unresolved dependencies.

## Full kernel build

```sh
native128/kbuild.sh "$tree" vmlinux
```

The build produces the init and architecture archives. NCC stops in kernel/fork.o at `__builtin_object_size(dst, 1)` in a bounds check. NCC needs object and subobject size tracking to evaluate known bounds and handle unknown ones correctly. To examine the failing input, run `native128/kbuild.sh "$tree" kernel/fork.i` and inspect `$tree/kernel/fork.i`.

## Remaining work

* nbit-cc preprocesses on the host and uses NCC for guest instructions. NCC handles a subset of GNU C. Multidimensional arrays, aggregate layout, integer conversions and inline assembly still need work. Some Kbuild optimization and warning flags are ignored.
* layout.py uses host Clang with 128-bit substitutes for selected offsets. These estimates and the width of Linux atomic_long_t require target validation before relying on kernel structures.
* The linker supports individual ELF objects with custom 128-bit relocations. Final archive resolution, linker scripts and image construction are incomplete. The head.vasm entry references start_kernel.
* The port needs memory initialization, exception handling, task context switches, Linux clock and interrupt integration, syscall support and initial userspace. The emulator's page walker is separate from this flat NOMMU port. Do not rely on process isolation.

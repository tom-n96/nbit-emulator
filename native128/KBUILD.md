# Linux 6.12 on nBit

This experimental single-core NOMMU configuration uses 128-bit physical addresses and pointers. The early image executes Linux start_kernel(), prints the kernel version and halts deliberately in the nBit setup_arch() test hook. The default compiler is the project’s Clang 20 frontend and LLVM IR backend. The math and console tests run as standalone guest images. Both init/main.c and kernel/fork.c compile to verified LLVM IR.

## Reproduce from the repository root

First [build the native128 Clang frontend and install llvmlite](../llvm/README.md#native128-clang-frontend-for-linux). Use JDK 17+, Bash, Git, curl, shasum, Python 3, Clang, a host C compiler, GNU make 4.x, flex, bison and bc. Tested on Apple Silicon with GNU make 4.4.1. Use a directory without spaces. Installation modifies a disposable source tree in place.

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
native128/kbuild.sh "$tree" config
native128/kbuild.sh "$tree" early
native128/kbuild.sh "$tree" math
native128/kbuild.sh "$tree" console
native128/kbuild.sh "$tree" init/main.ll
native128/kbuild.sh "$tree" kernel/fork.ll
```

Set MAKE to the absolute GNU make executable if installed under another name. Reinstall into a fresh tree after changing the overlay or kernel patch. Kbuild tracks compiler changes using a hash of the compiler inputs. The .ll targets save verified IR under build/ir.*. Inspect main.ll for the definition of start_kernel.

* **math** builds upstream lib/math/gcd.c and lib/math/int_sqrt.c through Kbuild with the patched Linux headers. A separate translation unit dereferences a stack pointer with bit 127 set. The caller tests small inputs and verifies the square root of the maximum unsigned long is 18446744073709551615. The scripts print the image directories under build/.
* **console** links the Linux character classification table and checks the UART transcript.

## Early boot image

The `early` target links the path from firmware through the first Linux banner. Kbuild preprocesses Linux 6.12 init/main.c, kernel/fork.c, kernel/cpu.c, init/version.c and the port's early.c and boot_test.c. Clang emits native128 IR for each. The early linker keeps the entry points and uses LLVM to drop code unreachable after the non-returning setup_arch hook. This target does not edit start_kernel or require the full vmlinux link.

The boot task has just enough state to reference the initial stack. Firmware supplies a high address and enters start_kernel. Linux writes STACK_END_MAGIC, disables interrupts, initializes CPU 0 and issues its own pr_notice for linux_banner. The early UART adapter handles only a single %s with an optional kernel log level. The two subsequent nBit messages come from the architecture test. Full printk, the normal init_task resources, initcall processing, memory initialization, scheduling and userspace are outside this image.

The script prints the directory containing early.nimg, linked.ll, kernel.vasm and the UART transcript. Run the generated image again with `java -jar nbit.jar boot128 path/to/early.nimg`. The packaged demo has early.nimg at its root. By default the early build uses nbit@guest for the compile identity. Override KBUILD_BUILD_USER and KBUILD_BUILD_HOST to customize it.

EarlyBootTest resolves the program counters from the kernel object and checks that the banner appears between entry to start_kernel and setup_arch. It also reads the four CPU masks and stack guard from guest memory. The guest independently checks those values, the CPU count and interrupt state. R4 is 1 on success, 2 for an unsupported format, 3 for a stack or IRQ failure, 4 for a CPU state failure and 5 for an unexpected exception.

## Full kernel build

```sh
native128/kbuild.sh "$tree" vmlinux
```

The Clang build currently stops during lowering of init/main.o at the kernel-specific placement of `__setup_set_reset_devices`. The backend rejects unsupported placements. It does not automatically fall back to NCC. The previously tested NCC path is available explicitly for comparison.

## Remaining work

* The backend supports scalar operations, external calls, byte strings and pointer tables. Kernel sections and registration records, more aggregate operations, inline assembly, indirect calls and atomics still require support.
* The host preprocessor uses a restricted set of target macros. The frontend accepts a fixed subset of compiler options. Review Linux warnings about 64-bit pointer type mismatches, conversions and atomic widths before relying on the ABI.
* The linker supports individual ELF objects with custom 128-bit relocations. Final archive resolution, linker scripts and image construction are incomplete. The head.vasm entry references start_kernel.
* The port needs memory initialization, exception handling, task context switches, Linux clock and interrupt integration, syscall support and initial userspace. The emulator's page walker is separate from this flat NOMMU port. Do not rely on process isolation.

## Legacy NCC probes

Prefix the command with `NBIT_CC=ncc` for these earlier probes, for example `NBIT_CC=ncc native128/kbuild.sh "$tree" init`. That path uses the old offset estimator and stops in kernel/fork.c during a full build.

* **abi** runs nbit_defconfig and prepare, builds the port's kernel ABI probe using Linux headers, tests flat page conversion at bit 127, links the interrupt flag routines and checks R4 for 0x8000000000000000000000000000002a.
* **timer** checks interrupt delivery, callback registration and removal over three ticks.
* **setup** exercises early parameter registration, ordered initcalls, a self-referential completion and a 16-byte round trip through the flat-memory user access routines. These routines assume accessible buffers and lack fault recovery.
* **init** builds init/built-in.a including main.o, version.o, do_mounts.o, noinitramfs.o and init_task.o. The extract128 tool selects cmdline_has_extra_options and linux_banner with their local dependencies from main.o and version.o. The guest verifies the default empty state and prints the banner. The test excludes start_kernel and its unresolved dependencies.

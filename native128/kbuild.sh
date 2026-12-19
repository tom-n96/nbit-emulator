#!/bin/bash
# Install only into a disposable upstream v6.12 tree. No kernel sources are fetched.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
tree=$(cd "${1:?Supply a disposable Linux v6.12 source directory}" && pwd)
cd "$root"
export PATH="$root/native128:$PATH"
if [[ ! -f "$tree/init/main.c" || ! -f "$tree/Makefile" ]]; then
    echo "Expected a Linux source directory" >&2
    exit 1
fi
if [[ "${2:-}" == install ]]; then
    [[ ! -e $tree/arch/nbit ]] || { echo "arch/nbit already exists" >&2; exit 1; }
    (cd "$tree" && git apply --check "$root/native128/linux-6.12.patch" &&
        git apply "$root/native128/linux-6.12.patch")
    cp -R native128/linux/arch/nbit "$tree/arch/"
    exit
fi
[[ -f $tree/arch/nbit/Kconfig && -f nbit.jar ]] || { echo "Run build.sh and install the overlay first" >&2; exit 1; }
# Kbuild tracks changed compiler commands. Recompile stale objects when the JAR changes.
export NBIT_CC=${NBIT_CC:-clang}
inputs=(nbit.jar native128/nbit-cc)
if [[ $NBIT_CC == clang ]]; then
    [[ -x build/nbit-clang ]] || { echo "Build the frontend with llvm/build-clang.sh" >&2; exit 1; }
    inputs+=(build/nbit-clang llvm/backend.py llvm/offsets.py)
elif [[ $NBIT_CC != ncc ]]; then
    echo "Unknown NBIT_CC: $NBIT_CC" >&2
    exit 1
fi
compiler_id=$(shasum -a 256 "${inputs[@]}" | shasum -a 256 | cut -c1-16)
probe() {
    if [[ $1 == *.c && $NBIT_CC == clang ]]; then
        nbit-cc -c "$1" -o "$2"
    else
        java -jar nbit.jar obj128 "$1" "$2"
    fi
}
flags=("KCFLAGS=-D__NBIT_COMPILER_ID=0x${compiler_id}ULL" -C "$tree" ARCH=nbit "NBIT_JAR=$root/nbit.jar" CC=nbit-cc LD=nbit-ld HOSTCC=cc)
if [[ -n ${NBIT_AR:-} ]]; then
    flags+=("AR=$NBIT_AR")
elif [[ -n ${NBIT_ZIG:-} ]]; then
    flags+=(AR=nbit-ar)
fi
if [[ $(uname) == Darwin ]]; then
    host="$root/build/nbit-host"
    mkdir -p "$host"
    cp "${NBIT_ELF_H:?Set NBIT_ELF_H to the musl elf.h file}" "$host/elf.h"
    printf '#define bswap_16(x) __builtin_bswap16(x)\n#define bswap_32(x) __builtin_bswap32(x)\n#define bswap_64(x) __builtin_bswap64(x)\n' >"$host/byteswap.h"
    flags+=("HOSTCFLAGS=-O2 -I$host")
fi
km() { "${MAKE:-make}" "${flags[@]}" "$@"; }
case "${2:-math}" in
config) km nbit_defconfig ;;
early)
    [[ $NBIT_CC == clang && -x build/nbit-early-link ]] || {
        echo "Build the Clang frontend and early linker with llvm/build-clang.sh" >&2
        exit 1
    }
    tmp=$(mktemp -d build/early.XXXXXX)
    # Avoid embedding the local account and host in a portable test image.
    export KBUILD_BUILD_USER=${KBUILD_BUILD_USER:-nbit}
    export KBUILD_BUILD_HOST=${KBUILD_BUILD_HOST:-guest}
    export KBUILD_BUILD_VERSION=${KBUILD_BUILD_VERSION:-1}
    units=(init/main kernel/fork kernel/cpu init/version arch/nbit/kernel/early arch/nbit/kernel/boot_test)
    km "${units[@]/%/.i}"
    ir=()
    for unit in "${units[@]}"; do
        file="$tmp/${unit##*/}.ll"
        build/nbit-clang "$tree/$unit.i" >"$file"
        ir+=("$file")
    done
    build/nbit-early-link "${ir[@]}" >"$tmp/linked.ll"
    grep -q '^define .*@start_kernel(' "$tmp/linked.ll"
    "$root/nbit-llc" --native-object --bits 128 "$tmp/linked.ll" -o "$tmp/kernel.vasm"
    for f in "$tree/arch/nbit/kernel/"{head,irq,boot_entry}.vasm "$tmp/kernel.vasm"; do
        java -jar nbit.jar obj128 "$f" "$tmp/$(basename "$f").o"
    done
    # The trace test resolves kernel-local addresses relative to the first object.
    nbit-ld -o "$tmp/early.nimg" "$tmp/"{kernel,head,irq,boot_entry}.vasm.o
    javac --release 17 -cp nbit.jar -d "$tmp" test/EarlyBootTest.java
    java -cp "nbit.jar:$tmp" EarlyBootTest "$tmp/kernel.vasm.o" "$tmp/early.nimg"
    java -jar nbit.jar boot128 "$tmp/early.nimg" | tee "$tmp/result"
    grep -q '^Linux version 6[.]12' "$tmp/result"
    grep -qx 'nBit: CPU 0 online, stack guard intact, interrupts masked' "$tmp/result"
    grep -qx 'nBit: early boot test halted in setup_arch' "$tmp/result"
    grep -qx 'R4 (unsigned) = 1' "$tmp/result"
    echo "Verified start_kernel through setup_arch in $tmp"
    ;;
init/main.ll|kernel/fork.ll)
    [[ $NBIT_CC == clang ]] || { echo "LLVM IR requires NBIT_CC=clang" >&2; exit 1; }
    km "${2%.ll}.i"
    tmp=$(mktemp -d build/ir.XXXXXX)
    ir="$tmp/$(basename "$2")"
    build/nbit-clang "$tree/${2%.ll}.i" >"$ir"
    grep -q '^target triple = "nbit-unknown-none"' "$ir"
    echo "Verified LLVM IR in $ir"
    ;;
abi)
    km nbit_defconfig
    km prepare arch/nbit/kernel/{abi,layout,irq,head}.o
    tmp=$(mktemp -d build/abi.XXXXXX)
    java -jar nbit.jar obj128 native128/probe/abi_start.vasm "$tmp/start.o"
    nbit-ld -o "$tmp/abi.nimg" "$tree/arch/nbit/kernel/"{abi,layout}.o "$tmp/start.o" "$tree/arch/nbit/kernel/irq.o"
    java -jar nbit.jar boot128 "$tmp/abi.nimg" | tee "$tmp/output"
    grep -Eq '^R4 +0x8000000000000000000000000000002a$' "$tmp/output"
    echo "Verified Kbuild ABI probe in $tmp"
    ;;
init)
    km init/ arch/nbit/kernel/early.o
    tmp=$(mktemp -d build/init.XXXXXX)
    java -jar nbit.jar extract128 "$tree/init/main.o" "$tmp/options.o" cmdline_has_extra_options
    java -jar nbit.jar extract128 "$tree/init/version.o" "$tmp/banner.o" linux_banner
    java -jar nbit.jar obj128 native128/probe/start.vasm "$tmp/start.o"
    probe native128/probe/init.c "$tmp/probe.o"
    nbit-ld -o "$tmp/init.nimg" "$tree/arch/nbit/kernel/early.o" "$tmp"/*.o
    java -jar nbit.jar boot128 "$tmp/init.nimg" | tee "$tmp/result"
    grep -q '^Linux version 6[.]12' "$tmp/result"
    grep -qx 'R4 (unsigned) = 1' "$tmp/result"
    echo "Verified isolated init objects in $tmp"
    ;;
setup)
    km arch/nbit/kernel/setup_test.o
    tmp=$(mktemp -d build/setup.XXXXXX)
    java -jar nbit.jar obj128 native128/probe/start.vasm "$tmp/start.o"
    nbit-ld -o "$tmp/setup.nimg" "$tree/arch/nbit/kernel/setup_test.o" "$tmp/start.o"
    java -jar nbit.jar boot128 "$tmp/setup.nimg" | tee "$tmp/result"
    grep -qx 'R4 (unsigned) = 1' "$tmp/result"
    echo "Verified Linux early_param registration in $tmp"
    ;;
console)
    km lib/ctype.o arch/nbit/kernel/{early,console_test}.o
    tmp=$(mktemp -d build/console.XXXXXX)
    java -jar nbit.jar obj128 native128/probe/start.vasm "$tmp/start.o"
    nbit-ld -o "$tmp/console.nimg" "$tmp/start.o" "$tree/lib/ctype.o" "$tree/arch/nbit/kernel/"{early,console_test}.o
    java -jar nbit.jar boot128 "$tmp/console.nimg" | tee "$tmp/result"
    grep -q '^nBit128 early console / kernel target 6\.12' "$tmp/result"
    grep -qx 'UART / ctype OK' "$tmp/result"
    grep -qx 'R4 (unsigned) = 1' "$tmp/result"
    echo "Verified early console in $tmp"
    ;;
timer)
    km arch/nbit/kernel/{timer,vector}.o
    tmp=$(mktemp -d build/timer.XXXXXX)
    for f in native128/probe/{timer.c,wait.vasm,start.vasm}; do
        probe "$f" "$tmp/$(basename "$f").o"
    done
    nbit-ld -o "$tmp/timer.nimg" "$tree/arch/nbit/kernel/"{timer,vector}.o "$tmp"/*.o
    java -jar nbit.jar boot128 "$tmp/timer.nimg" | tee "$tmp/result"
    grep -qx 'R4 (unsigned) = 3' "$tmp/result"
    echo "Verified timer callbacks in $tmp"
    ;;
math)
    km lib/math/{int_sqrt,gcd}.o
    tmp=$(mktemp -d build/math.XXXXXX)
    for f in native128/probe/math.c native128/probe/check.c native128/probe/pointer.c native128/probe/start.vasm; do
        probe "$f" "$tmp/$(basename "$f").o"
    done
    nbit-ld -o "$tmp/test.nimg" "$tree/lib/math/"{int_sqrt,gcd}.o "$tmp"/*.o
    java -jar nbit.jar boot128 "$tmp/test.nimg" | tee "$tmp/result"
    grep -qx 'R4 (unsigned) = 18446744073709551615' "$tmp/result"
    echo "Verified Linux gcd and int_sqrt in $tmp"
    ;;
kernel/fork.i|init/init_task.i|init/do_mounts.i|init/version.i|init/version.o|init/main.i|init/main.o|vmlinux|prepare) km "$2" ;;
*) echo "Unknown target" >&2; exit 1 ;;
esac

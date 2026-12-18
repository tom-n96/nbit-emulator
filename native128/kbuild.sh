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
flags=(-C "$tree" ARCH=nbit CC=nbit-cc LD=nbit-ld HOSTCC=cc)
if [[ $(uname) == Darwin ]]; then
    host="$root/build/nbit-host"
    mkdir -p "$host"
    cp "${NBIT_ELF_H:?Set NBIT_ELF_H to the musl elf.h file}" "$host/elf.h"
    printf '#define bswap_16(x) __builtin_bswap16(x)\n#define bswap_32(x) __builtin_bswap32(x)\n#define bswap_64(x) __builtin_bswap64(x)\n' >"$host/byteswap.h"
    flags+=("HOSTCFLAGS=-O2 -I$host")
fi
km() { "${MAKE:-make}" "${flags[@]}" "$@"; }
case "${2:-abi}" in
abi)
    km nbit_defconfig
    km prepare arch/nbit/kernel/abi.o
    tmp=$(mktemp -d build/abi.XXXXXX)
    java -jar nbit.jar obj128 native128/probe/abi_start.vasm "$tmp/start.o"
    java -jar nbit.jar obj128 "$tree/arch/nbit/kernel/irq.vasm" "$tmp/irq.o"
    nbit-ld -o "$tmp/abi.nimg" "$tree/arch/nbit/kernel/abi.o" "$tmp/start.o" "$tmp/irq.o"
    java -jar nbit.jar boot128 "$tmp/abi.nimg" | tee "$tmp/output"
    grep -Eq '^R4 +0x8000000000000000000000000000002a$' "$tmp/output"
    echo "Verified Kbuild ABI probe in $tmp"
    ;;
math)
    km lib/math/int_sqrt.o
    tmp=$(mktemp -d build/math.XXXXXX)
    for f in native128/probe/check.c native128/probe/pointer.c native128/probe/start.vasm; do
        java -jar nbit.jar obj128 "$f" "$tmp/$(basename "$f").o"
    done
    nbit-ld -o "$tmp/test.nimg" "$tree/lib/math/int_sqrt.o" "$tmp"/*.o
    java -jar nbit.jar boot128 "$tmp/test.nimg" | tee "$tmp/result"
    grep -qx 'R4 (unsigned) = 18446744073709551615' "$tmp/result"
    echo "Verified Linux int_sqrt in $tmp"
    ;;
init/main.o|vmlinux|prepare) km "$2" ;;
*) echo "Unknown target" >&2; exit 1 ;;
esac

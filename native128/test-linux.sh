#!/bin/sh
set -eu
src=${1:?Pass the path to Linux v6.12 lib/math/int_sqrt.c}
case "$src" in /*) ;; *) src="$PWD/$src";; esac
cd "$(dirname "$0")/.."
mkdir -p build
echo "a51e271e78ec485015762a62838c2919a050b1fceb9cf6d0e306558ab97ff846  $src" | shasum -a 256 -c -
cc -E -P -nostdinc -I native128/include "$src" >build/int_sqrt128.c
tmp=$(mktemp -d build/link.XXXXXX)
for file in build/int_sqrt128.c native128/probe/pointer.c native128/probe/check.c native128/probe/sqrt_main.c native128/probe/start.vasm; do
    java -jar nbit.jar obj128 "$file" "$tmp/$(basename "$file").nobj"
done
java -jar nbit.jar link128 "$tmp/probe.nimg" "$tmp"/*.nobj
java -jar nbit.jar boot128 "$tmp/probe.nimg" >build/int_sqrt128.log
cat build/int_sqrt128.log
grep -qx 'R4 (unsigned) = 18446744073709551615' build/int_sqrt128.log
echo "Validated linked image $tmp/probe.nimg"

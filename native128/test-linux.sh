#!/bin/sh
set -eu
src=${1:?Pass the path to Linux v6.12 lib/math/int_sqrt.c}
case "$src" in /*) ;; *) src="$PWD/$src";; esac
cd "$(dirname "$0")/.."
mkdir -p build
echo "a51e271e78ec485015762a62838c2919a050b1fceb9cf6d0e306558ab97ff846  $src" | shasum -a 256 -c -
cc -E -P -nostdinc -I native128/include "$src" >build/int_sqrt128.c
cat >>build/int_sqrt128.c <<'C'
unsigned long main(void) {
    if (int_sqrt(0) != 0 || int_sqrt(1) != 1 || int_sqrt(81) != 9) return 0;
    if (int_sqrt(1UL << 126) != (1UL << 63)) return 0;
    return int_sqrt(~0UL);
}
C
java -jar nbit.jar boot128 build/int_sqrt128.c >build/int_sqrt128.log
cat build/int_sqrt128.log
grep -qx 'R4 (unsigned) = 18446744073709551615' build/int_sqrt128.log

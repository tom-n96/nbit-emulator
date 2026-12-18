#include <asm/bitsperlong.h>
unsigned long __fls(unsigned long x) {
    unsigned long index = 0;
    while (x >>= 1) index++;
    return index;
}

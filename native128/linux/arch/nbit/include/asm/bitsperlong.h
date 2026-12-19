#ifndef NBIT_BITSPERLONG_H
#define NBIT_BITSPERLONG_H
#include <uapi/asm/bitsperlong.h>
#define BITS_PER_LONG __BITS_PER_LONG
#define BITS_PER_LONG_LONG __BITS_PER_LONG_LONG
#define small_const_nbits(n) (__builtin_constant_p(n) && (n) > 0 && (n) <= BITS_PER_LONG)
#endif

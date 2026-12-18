/* SPDX-License-Identifier: GPL-2.0 WITH Linux-syscall-note */
#ifndef _NBIT_TYPES_H
#define _NBIT_TYPES_H
#include <asm/bitsperlong.h>
#ifndef __ASSEMBLY__
typedef signed char __s8;
typedef unsigned char __u8;
typedef signed short __s16;
typedef unsigned short __u16;
typedef signed int __s32;
typedef unsigned int __u32;
typedef signed _BitInt(64) __s64;
typedef unsigned _BitInt(64) __u64;
#endif
#endif

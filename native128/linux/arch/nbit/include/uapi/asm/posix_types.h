/* SPDX-License-Identifier: GPL-2.0 WITH Linux-syscall-note */
#ifndef NBIT_POSIX_TYPES_H
#define NBIT_POSIX_TYPES_H
typedef unsigned long __kernel_size_t;
typedef signed long __kernel_ssize_t;
typedef signed long __kernel_ptrdiff_t;
#define __kernel_size_t __kernel_size_t
#include <asm-generic/posix_types.h>
#endif

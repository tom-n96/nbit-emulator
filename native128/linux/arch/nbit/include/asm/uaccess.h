/* SPDX-License-Identifier: GPL-2.0-only */
#ifndef _ASM_NBIT_UACCESS_H
#define _ASM_NBIT_UACCESS_H
#include <linux/types.h>

/* Flat NOMMU guest only. Callers must supply accessible ranges. */
static inline unsigned long nbit_copy_bytes(void *to, const void *from, unsigned long n)
{
	unsigned char *dst = to;
	const unsigned char *src = from;

	while (n) {
		*dst++ = *src++;
		n--;
	}
	return 0;
}

static inline unsigned long raw_copy_from_user(void *to, const void __user *from,
					       unsigned long n)
{
	return nbit_copy_bytes(to, (const void __force *)from, n);
}

static inline unsigned long raw_copy_to_user(void __user *to, const void *from,
					     unsigned long n)
{
	return nbit_copy_bytes((void __force *)to, from, n);
}
#include <asm-generic/uaccess.h>
#endif

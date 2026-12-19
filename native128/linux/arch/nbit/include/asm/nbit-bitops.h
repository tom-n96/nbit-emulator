/* SPDX-License-Identifier: GPL-2.0-only */
#ifndef _ASM_NBIT_ATOMIC_BITOPS_H
#define _ASM_NBIT_ATOMIC_BITOPS_H
#ifdef CONFIG_SMP
#error "nBit bit operations require a single processor"
#endif
/* The generic fallback casts a bitmap word to a 32-bit atomic_long_t.
 * Protect the full 128-bit read/modify/write against local interrupts. */
#define NBIT_BIT_OP(name, op)                                               \
static __always_inline int arch_test_and_##name##_bit(unsigned int nr,     \
					volatile unsigned long *p)         \
{                                                                           \
	unsigned long flags, old, mask = BIT_MASK(nr);                       \
	p += BIT_WORD(nr);                                                   \
	flags = arch_local_irq_save();                                       \
	old = *p;                                                            \
	*p = old op mask;                                                    \
	arch_local_irq_restore(flags);                                       \
	return !!(old & mask);                                               \
}                                                                           \
static __always_inline void arch_##name##_bit(unsigned int nr,              \
					volatile unsigned long *p)         \
{                                                                           \
	(void)arch_test_and_##name##_bit(nr, p);                             \
}

NBIT_BIT_OP(set, |)
NBIT_BIT_OP(clear, & ~)
NBIT_BIT_OP(change, ^)
#undef NBIT_BIT_OP
#include <asm-generic/bitops/instrumented-atomic.h>
#endif

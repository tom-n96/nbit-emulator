/* SPDX-License-Identifier: GPL-2.0-only */
#ifndef _ASM_NBIT_MMU_CONTEXT_H
#define _ASM_NBIT_MMU_CONTEXT_H
#ifdef CONFIG_MMU
#error "nBit switch_mm requires a flat NOMMU address space"
#endif
struct mm_struct;
struct task_struct;

/* Every task shares one physical map. There is no translation state to load. */
static inline void switch_mm(struct mm_struct *prev, struct mm_struct *next,
			     struct task_struct *task)
{
}

#include <asm-generic/mmu_context.h>
#endif

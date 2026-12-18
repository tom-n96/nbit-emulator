/* SPDX-License-Identifier: GPL-2.0-only */
#ifndef NBIT_PGTABLE_H
#define NBIT_PGTABLE_H
#include <asm/page.h>
#include <asm-generic/pgtable-nopmd.h>
#define PAGE_NONE __pgprot(0)
#define PAGE_SHARED __pgprot(0)
#define PAGE_COPY __pgprot(0)
#define PAGE_READONLY __pgprot(0)
#define PAGE_KERNEL __pgprot(0)
#define pgd_present(x) 1
#define pgd_none(x) 0
#define pgd_bad(x) 0
#define pgd_clear(x) do {} while (0)
#define swapper_pg_dir ((pgd_t *)0)
#define VMALLOC_START 0UL
#define VMALLOC_END (~0UL)
#endif

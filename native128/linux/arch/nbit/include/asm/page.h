/* SPDX-License-Identifier: GPL-2.0-only */
#ifndef NBIT_PAGE_H
#define NBIT_PAGE_H
#include <linux/const.h>
#define PAGE_SHIFT 12
#define PAGE_SIZE (_AC(1,UL) << PAGE_SHIFT)
#define PAGE_MASK (~(PAGE_SIZE - 1))
#define PAGE_OFFSET _AC(0x80000000000000000000000000000000,UL)
#define ARCH_PFN_OFFSET (PAGE_OFFSET >> PAGE_SHIFT)
#define __pa(x) ((unsigned long)(x))
#define __va(x) ((void *)(unsigned long)(x))
#ifndef __ASSEMBLY__
typedef struct page *pgtable_t;
typedef struct { unsigned long pte; } pte_t;
typedef struct { unsigned long pgd; } pgd_t;
typedef struct { unsigned long pgprot; } pgprot_t;
#define pte_val(x) ((x).pte)
#define pgd_val(x) ((x).pgd)
#define pgprot_val(x) ((x).pgprot)
#define __pte(x) ((pte_t){(x)})
#define __pgd(x) ((pgd_t){(x)})
#define __pgprot(x) ((pgprot_t){(x)})
#include <asm-generic/memory_model.h>
/* NOMMU: the direct map starts at the first physical frame. */
#define virt_to_page(addr) pfn_to_page(__pa(addr) >> PAGE_SHIFT)
#define page_to_virt(page) __va(page_to_pfn(page) << PAGE_SHIFT)
#define page_to_phys(page) (page_to_pfn(page) << PAGE_SHIFT)
#define clear_page(dst) __builtin_memset((dst), 0, PAGE_SIZE)
#define copy_page(dst, src) __builtin_memcpy((dst), (src), PAGE_SIZE)
#define clear_user_page(dst, addr, page) clear_page(dst)
#define copy_user_page(dst, src, addr, page) copy_page(dst, src)
#include <asm-generic/getorder.h>
#endif
#endif

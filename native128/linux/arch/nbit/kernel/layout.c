// SPDX-License-Identifier: GPL-2.0-only
#include <linux/mm_types.h>
#include <asm/signal.h>
#include <asm/elf.h>

_Static_assert(sizeof(elf_gregset_t) == 304, "register set");

_Static_assert(sizeof(sigset_t) == 16, "one signal word");
_Static_assert(sizeof(pgtable_t) == 16, "page table pointer");

/* Standalone ABI image only. Supply two descriptors for the flat map. */
struct page *mem_map;
struct probe_map { struct page frames[2]; };

unsigned long nbit_layout(void)
{
    struct probe_map map;
    struct page page;
    mem_map = &map.frames[0];
    if (virt_to_page(PAGE_OFFSET + PAGE_SIZE - 1) != &map.frames[0] ||
        virt_to_page(PAGE_OFFSET + PAGE_SIZE + 42) != &map.frames[1] ||
        page_to_virt(&map.frames[1]) != (void *)(PAGE_OFFSET + PAGE_SIZE))
        return 0;
    mem_map = 0;
    page.flags = 1UL << 127;
    page.index = 42;
    if (page.flags != (1UL << 127) || page.index != 42)
        return 0;
    return sizeof(struct page);
}

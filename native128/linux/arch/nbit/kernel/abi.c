// SPDX-License-Identifier: GPL-2.0-only
#include <linux/types.h>

unsigned long nbit_check_abi(uintptr_t address)
{
    phys_addr_t phys = address;
    size_t size = phys;
    u64 narrow = size;
    if (sizeof(size_t) != 16 || sizeof(ptrdiff_t) != 16 ||
        sizeof(void *) != 16 || sizeof(phys_addr_t) != 16 ||
        sizeof(uintptr_t) != 16 || sizeof(u64) != 8 || sizeof(u32) != 4)
        return 0;
    if (narrow != 42 || (size >> 127) != 1)
        return 0;
    return (uintptr_t)(void *)size;
}

extern unsigned long arch_local_save_flags(void);
extern void arch_local_irq_restore(unsigned long flags);

unsigned long nbit_irq_abi(void)
{
    unsigned long saved = arch_local_save_flags();
    arch_local_irq_restore(1);
    unsigned long enabled = arch_local_save_flags();
    arch_local_irq_restore(saved);
    return enabled && !arch_local_save_flags();
}

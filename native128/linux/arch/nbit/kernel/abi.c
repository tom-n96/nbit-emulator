// SPDX-License-Identifier: GPL-2.0-only
#include <linux/types.h>
#include <asm/irqflags.h>

unsigned long nbit_check_abi(uintptr_t address)
{
    phys_addr_t phys = address;
    size_t size = phys;
    u64 narrow = size;
    if (sizeof(size_t) != 16 || sizeof(ptrdiff_t) != 16 ||
        sizeof(void *) != 16 || sizeof(phys_addr_t) != 16 ||
        sizeof(loff_t) != 8 || sizeof(__kernel_time64_t) != 8 ||
        sizeof(uintptr_t) != 16 || sizeof(u64) != 8 || sizeof(u32) != 4)
        return 0;
    if (narrow != 42 || (size >> 127) != 1)
        return 0;
    return (uintptr_t)(void *)size;
}

unsigned long nbit_irq_abi(void)
{
    unsigned long saved = arch_local_irq_save();
    arch_local_irq_enable();
    unsigned long enabled = arch_local_irq_save();
    int masked = arch_irqs_disabled();
    arch_local_irq_restore(saved);
    return enabled && masked && arch_irqs_disabled();
}

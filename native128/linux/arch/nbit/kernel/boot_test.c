// SPDX-License-Identifier: GPL-2.0-only
/* Early-boot image only. No scheduler or task resources exist yet. */
#include <linux/sched.h>
#include <linux/sched/task_stack.h>
#include <linux/cpumask.h>
#include <linux/irqflags.h>
#include <linux/init.h>
#include <linux/magic.h>
#include <linux/printk.h>

extern void nbit_early_puts(const char *);
extern void __attribute__((noreturn)) nbit_boot_halt(unsigned long);
extern bool early_boot_irqs_disabled;
struct task_struct init_task;
struct thread_info *nbit_current_thread;

/* Firmware supplies the top of the downward-growing initial stack. */
void nbit_boot_stack(unsigned long top)
{
    nbit_current_thread = (struct thread_info *)(top - THREAD_SIZE);
    nbit_current_thread->task = &init_task;
    init_task.stack = nbit_current_thread;
}

/* The assembly entry passes the format and first pointer in R4 and R5. */
int nbit_early_printk(const char *fmt, const char *text)
{
    if (fmt[0] == 1 && fmt[1] >= '0' && fmt[1] <= '7')
        fmt += 2;
    if (fmt[0] != '%' || fmt[1] != 's' || fmt[2] || !text)
        nbit_boot_halt(2);
    nbit_early_puts(text);
    int n = 0;
    while (text[n])
        ++n;
    return n;
}

void __init __attribute__((noreturn)) setup_arch(char **cmdline)
{
    if (!early_boot_irqs_disabled || !irqs_disabled() ||
        *end_of_stack(&init_task) != STACK_END_MAGIC)
        nbit_boot_halt(3);
    if (!cpumask_test_cpu(0, &__cpu_online_mask) ||
        !cpumask_test_cpu(0, &__cpu_present_mask) ||
        !cpumask_test_cpu(0, &__cpu_active_mask) ||
        !cpumask_test_cpu(0, &__cpu_possible_mask) ||
        atomic_read(&__num_online_cpus) != 1)
        nbit_boot_halt(4);
    pr_notice("%s", "nBit: CPU 0 online, stack guard intact, interrupts masked\n");
    pr_notice("%s", "nBit: early boot test halted in setup_arch\n");
    nbit_boot_halt(1);
}

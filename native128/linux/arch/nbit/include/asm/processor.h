/* SPDX-License-Identifier: GPL-2.0-only */
#ifndef NBIT_PROCESSOR_H
#define NBIT_PROCESSOR_H
#include <asm/page.h>
#include <asm/ptrace.h>
#define TASK_SIZE PAGE_OFFSET
#define TASK_UNMAPPED_BASE (TASK_SIZE >> 1)
struct thread_struct {
    unsigned long sp, pc;
    unsigned long saved[4];
};
#define INIT_THREAD { .sp = 0 }
#define cpu_relax() barrier()
#define task_pt_regs(t) ((struct pt_regs *)((unsigned long)task_stack_page(t) + THREAD_SIZE) - 1)
#define KSTK_EIP(t) instruction_pointer(task_pt_regs(t))
#define KSTK_ESP(t) user_stack_pointer(task_pt_regs(t))
#endif

/* SPDX-License-Identifier: GPL-2.0-only */
#ifndef NBIT_THREAD_INFO_H
#define NBIT_THREAD_INFO_H
#include <asm/page.h>
#define THREAD_SIZE_ORDER 4
#define THREAD_SIZE (PAGE_SIZE << THREAD_SIZE_ORDER)
#ifndef __ASSEMBLY__
struct thread_info {
    struct task_struct *task;
    unsigned long flags;
    int preempt_count;
    unsigned int cpu;
};
#define INIT_THREAD_INFO(t) { .task = &(t), .preempt_count = INIT_PREEMPT_COUNT }
extern struct thread_info *nbit_current_thread;
#define current_thread_info() nbit_current_thread
#endif
#define TIF_SYSCALL_TRACE 0
#define TIF_NOTIFY_RESUME 1
#define TIF_SIGPENDING 2
#define TIF_NEED_RESCHED 3
#define TIF_SINGLESTEP 4
#define TIF_NOTIFY_SIGNAL 5
#define TIF_SYSCALL_TRACEPOINT 6
#define TIF_RESTORE_SIGMASK 7
#define TIF_MEMDIE 8
#endif

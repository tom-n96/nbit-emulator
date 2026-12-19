// SPDX-License-Identifier: GPL-2.0-only
#include <linux/types.h>
#include <asm/ptrace.h>

typedef void (*nbit_event_fn)(unsigned long);
static nbit_event_fn event_handler;
static unsigned long ticks;

void nbit_set_event_handler(nbit_event_fn handler)
{
    event_handler = handler;
}

void nbit_timer_interrupt(const struct user_regs_struct *frame)
{
    if (sizeof(struct user_regs_struct) != 304 || frame->cause != 6 ||
        !(frame->status & 2) || (frame->status & 1))
        return;
    ticks = ticks + 1;
    if (event_handler)
        event_handler(ticks);
}

unsigned long nbit_clock_read(void)
{
    unsigned long now;
    __asm__ __volatile__("mfsr timer,%0" : "=r"(now));
    return now;
}

void nbit_clock_arm(unsigned long delta)
{
    unsigned long deadline = nbit_clock_read() + delta;
    __asm__ __volatile__("mtsr timecmp,%0" : : "r"(deadline) : "memory");
}

/* SPDX-License-Identifier: GPL-2.0-only */
#ifndef _NBIT_PTRACE_H
#define _NBIT_PTRACE_H
#include <uapi/asm/ptrace.h>
struct pt_regs {
    struct user_regs_struct user;
};
#define user_mode(regs) ((regs)->user.status & 1)
#define instruction_pointer(regs) ((regs)->user.r[2])
#define user_stack_pointer(regs) ((regs)->user.r[0])
#endif

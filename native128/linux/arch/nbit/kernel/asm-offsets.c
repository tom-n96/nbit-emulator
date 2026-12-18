// SPDX-License-Identifier: GPL-2.0
#include <linux/kbuild.h>
#include <asm/ptrace.h>
int main(void)
{
    DEFINE(NBIT_SP, __builtin_offsetof(struct user_regs_struct, r[0]));
    DEFINE(NBIT_PC, __builtin_offsetof(struct user_regs_struct, r[2]));
    DEFINE(NBIT_STATUS, __builtin_offsetof(struct user_regs_struct, status));
    DEFINE(NBIT_CAUSE, __builtin_offsetof(struct user_regs_struct, cause));
    DEFINE(NBIT_BADADDR, __builtin_offsetof(struct user_regs_struct, badaddr));
    DEFINE(NBIT_FRAME, sizeof(struct user_regs_struct));
    return 0;
}

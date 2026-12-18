/* SPDX-License-Identifier: GPL-2.0 WITH Linux-syscall-note */
#ifndef _UAPI_NBIT_PTRACE_H
#define _UAPI_NBIT_PTRACE_H
struct user_regs_struct {
    unsigned long r[16];
    unsigned long status;
    unsigned long cause;
    unsigned long badaddr;
};
#endif

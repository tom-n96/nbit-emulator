/* SPDX-License-Identifier: GPL-2.0-only */
#ifndef NBIT_ELF_H
#define NBIT_ELF_H
#include <asm/ptrace.h>
#define ELF_CLASS ELFCLASS64
#define ELF_ARCH 0x4e42
#define ELF_DATA ELFDATA2MSB
#define ELF_EXEC_PAGESIZE 4096
#define ELF_PLATFORM "nbit128"
#define ELF_HWCAP 0UL
#define elf_check_arch(h) ((h)->e_machine == ELF_ARCH)
typedef unsigned long elf_greg_t;
#define ELF_NGREG (sizeof(struct user_regs_struct)/sizeof(elf_greg_t))
typedef elf_greg_t elf_gregset_t[ELF_NGREG];
typedef struct {} elf_fpregset_t;
#endif

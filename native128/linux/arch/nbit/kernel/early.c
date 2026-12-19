// SPDX-License-Identifier: GPL-2.0-only
#include <generated/utsrelease.h>

void nbit_early_puts(const char *text)
{
    volatile unsigned char *uart = (volatile unsigned char *)0x10000000UL;
    while (*text) {
        *uart = *text;
        text += 1;
    }
}

void nbit_early_init(void)
{
    nbit_early_puts("nBit128 early console / kernel target " UTS_RELEASE "\n");
}

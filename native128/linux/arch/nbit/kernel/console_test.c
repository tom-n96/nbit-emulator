// SPDX-License-Identifier: GPL-2.0-only
#include <linux/ctype.h>
extern void nbit_early_init(void);
extern void nbit_early_puts(const char *text);
static const char * const messages[] = { "FAIL\n", "UART / ctype OK\n" };

unsigned long main(void)
{
    unsigned long ok = isdigit('9') && !isdigit('x') && isspace('\n') && isalpha('Z');
    nbit_early_init();
    if (!((unsigned long)messages[ok] >> 127))
        return 0;
    nbit_early_puts(messages[ok]);
    return ok;
}

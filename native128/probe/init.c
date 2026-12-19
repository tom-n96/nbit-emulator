extern _Bool cmdline_has_extra_options(void);
extern const char linux_banner[];
extern void nbit_early_puts(const char *text);

unsigned long main(void)
{
    if (cmdline_has_extra_options() || linux_banner[0] != 'L')
        return 0;
    nbit_early_puts("Standalone init object test, version string follows\n");
    nbit_early_puts(linux_banner);
    return 1;
}

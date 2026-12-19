extern unsigned long int_sqrt(unsigned long x);
extern unsigned long test_pointer(unsigned long *x);

unsigned long check_sqrt(void) {
    unsigned long x = 1UL << 126;
    if (test_pointer(&x) != (1UL << 63)) return 0;
    if (x != (1UL << 63)) return 0;
    if (int_sqrt(0) != 0 || int_sqrt(1) != 1 || int_sqrt(81) != 9) return 0;
    return int_sqrt(~0UL);
}

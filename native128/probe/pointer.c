extern unsigned long int_sqrt(unsigned long x);

unsigned long test_pointer(unsigned long *x) {
    if (sizeof(void *) != 16 || sizeof(long) != 16 || ((unsigned long)x >> 127) != 1)
        return 0;
    *x = int_sqrt(*x);
    return *x;
}

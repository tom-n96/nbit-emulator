unsigned long probe(unsigned long *p) {
    *p = *p + 1;
    return (unsigned long)p;
}

unsigned long main(void) {
    unsigned long value = 41;
    unsigned long address = probe(&value);
    unsigned char *uart = (unsigned char *)0x10000000;
    if (sizeof(void *) == 16 && sizeof(long) == 16 && value == 42 && (address >> 127)) {
        *uart = 79;
        *uart = 75;
        *uart = 10;
        return address;
    }
    return 0;
}

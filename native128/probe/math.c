extern unsigned long gcd(unsigned long a, unsigned long b);
extern unsigned long check_sqrt(void);

unsigned long main(void)
{
    unsigned long scale = 1UL << 120;
    if (gcd(0, scale) != scale || gcd(48, 18) != 6)
        return 0;
    if (gcd(99 * scale, 153 * scale) != 9 * scale)
        return 0;
    return check_sqrt();
}

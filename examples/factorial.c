// Try --bits 128 or wider.
nuint factorial(nuint n) {
    nuint product = 1;
    while (n > 1) {
        product *= n;
        n--;
    }
    return product;
}

nuint main(void) {
    return factorial(30);
}

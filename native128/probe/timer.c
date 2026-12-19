typedef void (*nbit_event_fn)(unsigned long);
extern void nbit_set_event_handler(nbit_event_fn handler);
extern void wait_tick(void);
static unsigned long observed;
static void count(unsigned long tick) { observed = observed + tick; }
static nbit_event_fn callback = count;

unsigned long main(void)
{
    nbit_set_event_handler(callback);
    wait_tick();
    wait_tick();
    nbit_set_event_handler(0);
    wait_tick();
    return observed;
}

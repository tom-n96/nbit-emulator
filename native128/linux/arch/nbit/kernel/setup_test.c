// SPDX-License-Identifier: GPL-2.0-only
#include <linux/init.h>
#include <linux/uaccess.h>
#include <linux/completion.h>

static DECLARE_COMPLETION(ready);

static int __init read_option(char *value)
{
    return value[0] == 'y';
}
early_param("nbit", read_option);

static int __init last(void) { return 7; }
static int __init root(void) { return 5; }
late_initcall(last);
rootfs_initcall(root);

unsigned long main(void)
{
    const struct obs_kernel_param *p = __setup_start;
    unsigned long source = (1UL << 127) | 42;
    unsigned long user = 0;
    unsigned long result = 0;
    if (raw_copy_to_user(&user, &source, sizeof(source)) ||
        raw_copy_from_user(&result, &user, sizeof(result)) ||
        raw_copy_from_user(&result, &ready.done, 0) || result != source)
        return 0;
    if (__initcall_end - __initcall_start != 2 ||
        __initcall_start[0]() != 5 || __initcall_start[1]() != 7)
        return 0;
    if (ready.done || ready.wait.task_list.next != &ready.wait.task_list ||
        ready.wait.task_list.prev != &ready.wait.task_list)
        return 0;
    if (p + 1 != __setup_end || !p->early || p->str[0] != 'n')
        return 0;
    return p->setup_func("yes");
}

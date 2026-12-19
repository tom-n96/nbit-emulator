# Experimental nBit native128 target

This is a single-core platform and an early compiler ABI for work on a Linux port. The [early Linux image](KBUILD.md#early-boot-image) reaches setup_arch and halts before memory initialization. The default emulator and editor still use the legacy ABI. Run these commands from the repository root after building with JDK 17 or later.

```sh
sh build.sh
java -jar nbit.jar boot128 examples/boot128.c
java -jar nbit.jar boot128 examples/traps128.vasm
java -jar nbit.jar boot128 examples/user128.vasm
```

The first program prints OK and returns a high stack address in R4. The second prints T on the timer interrupt and S on a syscall. The third constructs guest page tables, enters user mode, attempts a prohibited store, prints P from the handler, resumes and prints S on a syscall. These are standalone diagnostics. Boot128 accepts an optional instruction/tick budget after the file path, defaulting to one million.

## Real Linux source test

```sh
curl -fsSL https://raw.githubusercontent.com/torvalds/linux/v6.12/lib/math/int_sqrt.c -o build/int_sqrt.c
sh native128/test-linux.sh build/int_sqrt.c
```

The test verifies the SHA-256 of Linux v6.12 lib/math/int_sqrt.c. It uses the host C preprocessor with the isolated headers in this directory. The supplied __fls helper and empty symbol-export macro replace kernel dependencies. The script links separate caller and entry objects, compiles the result with ncc, executes it on the high-address target and checks floor(sqrt(2^128 - 1)) = 18446744073709551615. This tests one unmodified source file outside Kbuild. The headers here are test scaffolding.

## ABI and boot

Big-endian, 8-bit char, 16-bit short, 32-bit int, 128-bit long, long long, pointers and stack slots. Calls and absolute branches use full-width targets. PC starts at 0x80000000000000000000000000100000, SP starts 16 MiB above it, and the machine starts in physical supervisor mode. The assembler resolves labels against the selected origin. Boot128 also loads linked .nimg images with 128-bit base, entry and stack addresses. The C frontend adds address-of for local scalars, basic typed dereference and assignment, pointer plus/minus integer, casts and sizeof. Supported pointee access sizes are 1, 2, 4, 8 and 16 bytes. There is no full C pointer type checker or general alias analysis. Use unsigned long for pointer-sized unsigned integers.

## Privileged architecture

* MFSR CSR,Rn reads a system register. MTSR CSR,Rn writes one. System operands use R4–R15. STATUS bits 0, 1, 2 select user mode, interrupt delivery and paging. User mode requires paging. User code cannot issue privileged operations.
* VBR is a physical handler PC. Trap entry saves STATUS to SAVED and return PC to EPC, records CAUSE and BADADDR, masks interrupts and disables paging. Entry from user mode saves SP in USP and switches to KSP. IRET restores the saved state. Save general registers in guest software. Nested traps and missing vectors stop with a host diagnostic.
* CAUSE values 1–7 mean read, write, execute, illegal instruction, SYSCALL, timer, UART receive. Faults restart at the faulting instruction unless EPC is changed. SYSCALL resumes at the following instruction. TIMER advances per step including WFI ticks. Nonzero TIMECMP triggers at or after the deadline until changed. HALT stops execution.
* Byte I/O at physical 0x10000000 sends or receives a byte. Board128.receive queues input and asserts IRQ until drained. The CLI buffers serial output until execution ends.
* PTBR points to a physical 4 KiB root page. Fifteen levels index virtual bits 127–124 then fourteen 8-bit groups down through bit 12. The remaining 12 bits select a byte. Each big-endian 16-byte entry holds an aligned physical base. Bit 0 is valid. Leaf bits 1, 2, 3 and 4 grant read, write, execute and user access. The interpreter walks the tree on demand without a TLB. The debugger reads physical memory.
* CAS Ra,Re,Rn compares the aligned 128-bit word pointed to by Ra with Re, stores Rn on equality and returns the previous word in Re. FENCE executes a JVM full fence. CAS is indivisible in this single-core interpreter only.

## Linux port

See the [Kbuild instructions and current limits](KBUILD.md) for the arch/nbit overlay, kernel patch, ABI, timer, math, console, registration and isolated Linux init tests, and the incomplete vmlinux build.

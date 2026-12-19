# nBit Emulator and ncc

See the [configurable LLVM IR backend](llvm/README.md) for width-selectable bare-metal code generation with `nbit-llc`.

See the [experimental native128 platform](native128/README.md) for high-address boot, supervisor and MMU tests, and [Linux 6.12 Kbuild tests](native128/KBUILD.md). Kbuild defaults to the nBit Clang frontend. The [early image](native128/KBUILD.md#early-boot-image) runs Linux start_kernel(), prints the version banner and stops in setup_arch. Run the packaged image with `java -jar nbit.jar boot128 early.nimg`. The full kernel build is incomplete.

Java 17+ emulator and integer C compiler for macOS, Windows and Linux. Build from the repository root with `sh build.sh` to create `nbit.jar`. No third-party dependencies are required.

## Compile C with ncc

Build with `sh build.sh`, then run `./ncc examples/factorial.c --bits 128 --run`. The Swing editor also opens .c files and displays generated assembly. Read the [compiler guide](NCC.md) for the supported integer C subset, command-line options, and calling convention.

## Run

From the extracted folder, start the Swing editor with this command.

```sh
java -jar nbit.jar
```

The editor opens with the multiplication example. Choose **Run** to see 36 in R12 and memory at address 0. **Pause** suspends execution between instructions. **Step** executes one instruction. **Assemble / Reset** reloads the program and clears memory. After STOP, Run and Step start over. Enter a decimal or 0x-prefixed address and choose **Read** to inspect one CPU-width value. Open selects the input format by filename. Reopen a .vasm file to return to source mode after opening a .vbin file.

The command line also works without a display.

```sh
java -jar nbit.jar run examples/multiplicationtest.vasm
java -jar nbit.jar assemble examples/multiplicationtest.vasm product.vbin 128
java -jar nbit.jar run product.vbin 128 100000
```

The optional bit width defaults to 64. Use the same width when assembling and running. The binary has no width header. The cycle limit defaults to one million instructions. The optional final argument selects an engine. Assembly creates a new file and refuses to overwrite an existing file.

## Addressing and sparse memory

The **Address bits** field defaults to `auto`, matching the register width. Choose any byte multiple from 16 through the register width. **Bus bits** defaults to 64 and accepts byte multiples from 8 through 65528. Changing either setting takes effect on reset or the next Step or Run. The bus limits bytes per transfer, without adding wait cycles. The address unit handles PC, SP, indexed addressing and auto-increment independently of the data ALU.

Run the included 128-bit example and inspect the destination above 2^64.

```sh
java -jar nbit.jar run examples/wide.vasm 128 --address-bits=128 --bus-bits=64 --inspect=0x10000000000002000
```

R4 and the selected memory location should both contain `0x112233445566778899aabbccddeeff00`. In Swing set Bits to 128 before opening wide.vasm. Enter the same hexadecimal address in Address and choose Read after Run.

* The PC starts at 46500 and the stack grows down from 40000. Memory is byte-addressed. Missing pages read as zero. The first write to a page or loading code there allocates 4096 bytes of data plus bookkeeping. The inspector shows the number of allocated pages. Physical storage depends on the JVM heap.
* Addresses through 0xffffffffffffffff use unboxed page numbers with a last-page cache. Larger addresses use full-width keys. A multi-byte transfer may cross pages, cross 2^64, or wrap at the top of the configured address space. Address arithmetic wraps modulo 2^addressBits, including when a narrower address bus is selected. The inspector rejects out-of-range starting addresses.
* Short absolute and ordinary indexed extensions are unsigned 16-bit values. Short PC offsets are signed. For wide operands, a 0x0F01 (source), 0x0F02 (destination) or 0x0F03 (both) prefix precedes the instruction, and the marked offsets occupy one register width each. This includes symbolic offsets on CPUs wider than 16 bits so the two assembler passes agree. Negative displacements use two's complement. Transfer size remains independent of address size.
* Original multiplication binaries still run. Reassemble old programs that relied on 16-bit wraparound or set Address bits to 16. Older emulators cannot decode the new prefixes. Binary images still require matching register widths. Relative jumps retain their 511-byte range. Use BR or CALL with an immediate or register for longer transfers.

## Engines and performance

Select the engine in the first toolbar row. Changing engine or lookahead resets execution on the next Step or Run. The worker publishes progress every 256 instructions, and Swing samples that counter five times a second. Pause to inspect a consistent register and memory snapshot.

| CLI argument | Behavior |
| --- | --- |
| optimized | Default. A 16 KiB table generated from the original gate equations returns the eight output signals of each slice. Carry ripples between slices. |
| lookahead | Optimized engine with **74182 lookahead** checked. Groups of four recursively combine generate and propagate signals to compute carry inputs for binary addition and subtraction. |
| gate | Evaluates the 74181 equations for every data ALU nibble. |
| native | Uses Java long arithmetic with unsigned carry across limbs. Useful as a reference and for throughput. |

All engines keep registers in little-endian arrays of 64-bit limbs. The external memory layout remains big-endian. Operands, ALU scratch space and the optional hierarchy are allocated once per CPU. Every engine handles decimal carries digit by digit. All engines share the dedicated address unit.

```sh
java -jar nbit.jar run examples/multiplicationtest.vasm 64 1000000 gate
java -jar nbit.jar run examples/multiplicationtest.vasm 256 1000000 lookahead
java -Xmx512m -jar nbit.jar benchmark
```

The benchmark emits CSV for a repeating ADD/XOR/SUB/JMP program and isolated full-width ADD. Each case runs batches of 1024 operations, warming up for at least 150 ms and measuring for at least 350 ms. Allocation is measured on the executing thread using the JDK management bean when available (NaN otherwise). Setup, assembly, output formatting and Swing are excluded. See [benchmark results](BENCHMARKS.md) for historical medians before the paging upgrade and a separate post-upgrade sample. These short runs are indicative, and performance depends on the workload and JVM.

## Build and test

With JDK 17 or newer, run `sh build.sh` on macOS or Linux. On Windows use these commands in PowerShell.

```powershell
javac --release 17 -encoding UTF-8 -d build src/*.java test/*.java
java "-Djava.awt.headless=true" -cp build Tests
jar --create --file nbit.jar --main-class Main -C build .
```

## Architecture and compatibility

* R0 is the stack pointer (40000), R1 holds status (C, Z, N, interrupt enable and V at bits 0, 1, 2, 3 and 8), R2 is the program counter (46500), and R3 reads zero. The sparse address space contains 2^addressBits bytes. Values are big-endian.
* Arithmetic and logic use chained four-bit 74181 slices. Choose a multiple of eight from 16 to 65528. The image must fit from the load address to the end of the address space. Image files are still loaded into Java arrays.
* .B, .W, .D, .Q and .M transfer 1, 2, 4, 8 and full-width bytes. The default is .M. Register-only operations use the full ALU width. Non-byte instructions with memory or immediate operands include a 16-bit byte count. Smaller memory reads zero-extend. Stores truncate. Stack slots are full width.
* Use R4, #42, #0x2A, #2AH, #101010B, &100, 4(R5), @R5 or @R5+. Bare numbers are PC-relative offsets. Bare labels resolve relative to the PC after their extension word. Use #label for a code address. Jumps accept label or (label) within 511 bytes of the next instruction. Semicolons begin comments. DB generates initialization instructions for a number or a zero-terminated string at 10000 plus its program offset.
* The assembler supports MOV ADD ADDC SUBC SUB CMP DADD BIT BIC BIS XOR AND, RRC SWPB RRA SXT PUSH CALL RETI, conditional branches, JMP, STOP and the original pseudo-instructions. See src/Assembler.java for expansions. This is the project's custom ISA and text .vbin format, not an MSP430 binary loader.
* CALL pushes the next PC, RET pops it, and RETI pops status then PC. No interrupt source is simulated. DADD performs packed decimal addition. Signed jumps use N and V. Hex literals are unsigned bit patterns. Invalid instructions and memory accesses report errors. Code labels use the actual load address. Gate timing is not simulated.
* Both upstream examples are preserved. The source loads 6 twice and yields 36. The checked-in binary loads 0x600 twice and yields 2359296 at 64 bits. Tests verify that changing those two source literals to 0x600 reproduces the original binary exactly.

## 74181 implementation

[src/Alu74181.java](src/Alu74181.java) ports the original LogicUnits.cs functions logicUnit74181, carryChain74181, alu74181 and the chaining path in aluCpu. The four-bit slice accepts A, B, select S3..S0, carry-in and logic mode. It exposes F, group generate, group propagate, the original inverted comparator pin and active-low carry output. Each higher slice takes the inverted carry output from the preceding slice.

ADD uses arithmetic select 9. SUB uses 6 with carry-in set for no borrow. Logic selects B, 9, E and D implement OR, XOR, AND and A AND NOT B. DADD uses a second addition of 6 for decimal correction. The address unit uses unsigned limb arithmetic with carry and borrow. Shifts and byte swaps remain separate. BigInteger is used for assembly, inspection, the standalone reference API and test comparisons. CPU execution uses primitive buffers. The Java CPU retains the port's instruction-level flag rules. This models gates functionally without propagation delays.

[test/AluTests.java](test/AluTests.java) checks all 16,384 pin combinations against a serial gate model and 528 multi-slice cases up to 65,528 bits.

## Eclipse

Use File → Import → General → Existing Projects into Workspace. Choose the extracted nbit-java directory or the ZIP archive. Use a JDK 17 or newer. Run src/Main.java as a Java Application to open the editor, or test/Tests.java to run the checks.

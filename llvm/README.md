# Configurable nBit LLVM IR backend

`nbit-llc` translates a single LLVM IR module to nBit assembly. LLVM 20 parses and verifies the IR through llvmlite. The optional `-O` pipeline runs LLVM InstCombine and SimplifyCFG before instruction selection. Code generation is standalone. This does not register an LLVM TargetMachine with stock llc or add an nBit C ABI to Clang.

## Build and run

Run from the project root using JDK 17+, a POSIX shell and Python 3.13.

```sh
sh build.sh
python3 -m venv build/llvm-env
build/llvm-env/bin/python -m pip install -r llvm/requirements.txt
./nbit-llc examples/word.ll.in --bits 96 --run
./nbit-llc examples/word.ll.in --bits 256 -O -o build/word.vasm
java -jar nbit.jar word-run build/word.vasm
./nbit-llc examples/loop.ll.in --bits 24 --run
build/llvm-env/bin/python -B llvm/test_backend.py
```

Set NBIT_PYTHON to use another Python executable with the pinned dependency. Use `--print-layout --bits 192` to see the target layout. Without -o or --run the tool prints assembly.

## Width and ABI

Select any byte multiple from 16 through 65528 bits at compile time. Code, pointers, the address bus and register slots use the selected width. The loader reads it from the assembly header. The first instruction is at 2^(N-1) and the downward-growing stack starts at 3 × 2^(N-2). Use word-run for this profile. The legacy run command uses a different origin.

The ABI is big endian with byte-aligned scalar storage. The first four arguments use R4–R7, results use R4 and R15 holds the frame pointer. SSA values spill to full-width stack slots. The caller and callee must use the same width. Large widths cost more memory and cycles. There is no automatic stack collision detection during execution.

Use ordinary target-neutral LLVM IR with an argument-free scalar main. In templates, @BITS@ expands to the decimal width before LLVM parsing. For example, i@BITS@ becomes i96 at 96 bits. Fixed LLVM types retain their explicit widths. Foreign target triples and mismatched layouts are rejected. Regenerate IR from its source for the intended ABI instead of removing host layout information.

The word example passes a stack pointer through a store, load and separate function. R4 should be the initial stack address minus three words. The loop example uses two phi nodes and returns 720. Integration tests cover 11 widths from 16 through 1024 bits. The entire allowed range has not been exhaustively tested.

## Current limits

The backend handles scalar integer arithmetic, shifts, comparisons, select, casts, branches, phi nodes, direct fixed-arity calls, static stack allocation, scalar pointer indexing and loads/stores of bytes, 16-, 32-, 64-bit or full-width values within the word size. Use align 1 for stack objects. Unsupported instructions such as division, indirect calls and atomic accesses produce errors. Optimizations can introduce unsupported IR.

This is a bare-metal profile. Global data, external libraries, object linking, OS services, kernel code generation and the privileged Linux port remain outside this backend. The native128 experiments keep their existing ABI.

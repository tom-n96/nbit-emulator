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

This is a bare-metal profile. Use the separate native object mode below for kernel experiments, external symbols and limited global data support.

## Native128 Clang frontend for Linux

The Linux profile uses a project-local Clang 20 frontend linked against libclang-cpp and LLVM. Its TargetInfo sets big-endian byte order, 128-bit pointers, long and long long, and 32-bit int before Clang builds the AST. The Linux overlay uses _BitInt(64) for fixed-width 64-bit integers. The profile currently fixes the native object ABI at 128 bits. The variable-width IR examples above retain their separate bare-metal ABI.

On Apple Silicon, from the project root, prepare the Python environment above, then run the following with Conda installed.

```sh
export LLVM_PREFIX="$PWD/build/llvm20"
conda create --yes --prefix "$LLVM_PREFIX" --file llvm/clang20-osx-arm64.txt
llvm/build-clang.sh
build/llvm-env/bin/python -B llvm/test_clang.py
```

The explicit package list pins the development libraries used on macOS arm64. On other hosts supply a compatible LLVM 20.1.8 installation with Clang C++ headers, libclang-cpp and libLLVM via LLVM_PREFIX. Other platforms have not been tested.

```sh
build/nbit-clang native128/probe/pointer.c > build/pointer.ll
./nbit-llc --native-object --bits 128 -O build/pointer.ll -o build/pointer.vasm
```

The driver consumes freestanding C or a preprocessed translation unit. Kbuild handles the include paths through the host preprocessor. Clang parses C, computes layouts and emits verified LLVM IR. The standalone backend applies LLVM passes and emits assembly for the Java assembler and linker. Native objects share the C symbol encoding used by the assembly entry points. This driver does not install a target in system Clang or llc.

The regression test verifies C structure offsets, computes a known object bound and dereferences a bit-127 stack pointer across two linked objects. See [Kbuild](../native128/KBUILD.md) for kernel tests and limitations.

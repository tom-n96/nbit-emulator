#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
prefix=${LLVM_PREFIX:?Set LLVM_PREFIX to the LLVM 20 development installation}
mkdir -p build
"${CXX:-clang++}" -std=c++17 -fno-rtti -isystem "$prefix/include" llvm/nbit-clang.cpp \
    -L"$prefix/lib" -Wl,-rpath,"$prefix/lib" -lclang-cpp -lLLVM -o build/nbit-clang

// Link just the Linux boot path reachable before the nBit setup_arch halt.
#include <llvm/IR/Module.h>
#include <llvm/IR/Verifier.h>
#include <llvm/IRReader/IRReader.h>
#include <llvm/Linker/Linker.h>
#include <llvm/Passes/PassBuilder.h>
#include <llvm/Support/SourceMgr.h>
#include <llvm/Transforms/IPO/Internalize.h>
#include <llvm/Transforms/IPO/GlobalDCE.h>
using namespace llvm;

int main(int argc, char **argv) {
  LLVMContext ctx;
  SMDiagnostic error;
  std::unique_ptr<Module> image;
  if (argc < 2) return 2;
  for (int i = 1; i < argc; ++i) {
    auto unit = parseIRFile(argv[i], error, ctx);
    if (!unit) { error.print(argv[0], errs()); return 1; }
    if (unit->getTargetTriple() != "nbit-unknown-none" ||
        unit->getDataLayout().getPointerSizeInBits() != 128 ||
        !unit->getDataLayout().isBigEndian() || verifyModule(*unit, &errs()))
      return 1;
    // This image stops before initcalls, exports or module loading.
    for (auto key : {"llvm.used", "llvm.compiler.used"})
      if (auto *g = unit->getNamedGlobal(key)) g->eraseFromParent();
    if (!image) image = std::move(unit);
    else if (Linker::linkModules(*image, std::move(unit))) return 1;
  }
  auto *setup = image->getFunction("setup_arch");
  auto *start = image->getFunction("start_kernel");
  if (!setup || setup->isDeclaration() || !setup->doesNotReturn() ||
      !start || start->isDeclaration()) {
    errs() << "Expected Linux start_kernel and non-returning early setup_arch\n";
    return 1;
  }
  internalizeModule(*image, [](const GlobalValue &v) {
    return v.getName() == "start_kernel" || v.getName() == "nbit_boot_stack" ||
           v.getName() == "nbit_early_printk";
  });
  PassBuilder pb;
  LoopAnalysisManager loops;
  FunctionAnalysisManager functions;
  CGSCCAnalysisManager scc;
  ModuleAnalysisManager modules;
  pb.registerModuleAnalyses(modules);
  pb.registerCGSCCAnalyses(scc);
  pb.registerFunctionAnalyses(functions);
  pb.registerLoopAnalyses(loops);
  pb.crossRegisterProxies(loops, functions, scc, modules);
  ModulePassManager passes;
  passes.addPass(GlobalDCEPass());
  passes.addPass(pb.buildPerModuleDefaultPipeline(OptimizationLevel::O1));
  passes.run(*image, modules);
  if (verifyModule(*image, &errs())) return 1;
  image->print(outs(), nullptr);
}

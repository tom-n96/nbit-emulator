// Freestanding C -> LLVM IR. Set the target before constructing the AST.
#include <clang/Basic/TargetInfo.h>
#include <clang/Frontend/CompilerInstance.h>
#include <clang/CodeGen/ModuleBuilder.h>
#include <clang/Parse/ParseAST.h>
#include <clang/Lex/Preprocessor.h>
#include <llvm/IR/Module.h>
#include <llvm/Support/Signals.h>
#include <llvm/IR/Verifier.h>
#include <llvm/Support/VirtualFileSystem.h>

using namespace clang;

class NBitTarget final : public TargetInfo {
public:
  NBitTarget() : TargetInfo(llvm::Triple("nbit-unknown-none")) {
    BigEndian = true;
    PointerWidth = PointerAlign = 128;
    LongWidth = LongAlign = LongLongWidth = LongLongAlign = 128;
    WCharType = UnsignedShort;
    SizeType = UnsignedLong;
    PtrDiffType = IntPtrType = SignedLong;
    resetDataLayout("E-p:128:128-i64:64-i128:128-n32:128-S128");
  }
  bool hasBitIntType() const override { return true; }
  void getTargetDefines(const LangOptions &, MacroBuilder &) const override {}
  ArrayRef<Builtin::Info> getTargetBuiltins() const override { return {}; }
  BuiltinVaListKind getBuiltinVaListKind() const override { return VoidPtrBuiltinVaList; }
  ArrayRef<const char *> getGCCRegNames() const override { return {}; }
  ArrayRef<GCCRegAlias> getGCCRegAliases() const override { return {}; }
  bool validateAsmConstraint(const char *&, ConstraintInfo &) const override { return false; }
  std::string_view getClobbers() const override { return ""; }
};

// This standalone driver provides its own single-target Clang factory.
TargetInfo *TargetInfo::CreateTargetInfo(DiagnosticsEngine &,
    const std::shared_ptr<TargetOptions> &opts) {
  auto *target = new NBitTarget();
  target->TargetOpts = opts;
  return target;
}

int main(int argc, char **argv) {
  llvm::sys::PrintStackTraceOnErrorSignal(argv[0]);
  if (argc != 2) return 2;
  CompilerInstance ci;
  auto fs = llvm::vfs::getRealFileSystem();
  ci.createDiagnostics(*fs);
  const char *args[] = {"-triple","nbit-unknown-none","-ffreestanding",
                        "-Wno-unused-value","-fno-signed-char","-relaxed-aliasing","-std=gnu11","-O1","-x","c",argv[1]};
  if (!CompilerInvocation::CreateFromArgs(ci.getInvocation(),args,ci.getDiagnostics())) return 1;
  ProcessWarningOptions(ci.getDiagnostics(),ci.getDiagnosticOpts(),*fs);
  ci.setTarget(TargetInfo::CreateTargetInfo(ci.getDiagnostics(), std::make_shared<TargetOptions>(ci.getTargetOpts())));
  ci.createFileManager();
  ci.createSourceManager(ci.getFileManager());
  ci.createPreprocessor(TU_Complete);
  auto &pp = ci.getPreprocessor();
  pp.getBuiltinInfo().initializeBuiltins(pp.getIdentifierTable(),ci.getLangOpts());
  ci.createASTContext();
  if (!ci.InitializeSourceManager(ci.getFrontendOpts().Inputs[0])) return 1;
  llvm::LLVMContext ctx;
  std::unique_ptr<CodeGenerator> gen(CreateLLVMCodeGen(
      ci.getDiagnostics(),"nbit",fs,ci.getHeaderSearchOpts(),
      ci.getPreprocessorOpts(),ci.getCodeGenOpts(),ctx));
  gen->Initialize(ci.getASTContext());
  ci.getDiagnosticClient().BeginSourceFile(ci.getLangOpts(),&pp);
  ParseAST(pp,gen.get(),ci.getASTContext());
  ci.getDiagnosticClient().EndSourceFile();
  if (ci.getDiagnostics().hasErrorOccurred()) return 1;
  std::unique_ptr<llvm::Module> module(gen->ReleaseModule());
  if (!module || llvm::verifyModule(*module,&llvm::errs())) return 1;
  module->print(llvm::outs(),nullptr);
}

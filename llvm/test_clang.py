"""Integration test for the Clang 20 frontend, backend, linker and native guest."""
import subprocess
import tempfile
import unittest
from pathlib import Path

from backend import Backend

ROOT = Path(__file__).resolve().parents[1]


class ClangTests(unittest.TestCase):
    def test_native(self):
        sources = {
            "caller": """
                struct layout { char c; void *p; unsigned long n; };
                _Static_assert(sizeof(void *) == 16 && sizeof(long) == 16, "word");
                _Static_assert(__builtin_offsetof(struct layout, p) == 16, "offset");
                _Static_assert(sizeof(struct layout) == 48, "struct size");
                _Static_assert(sizeof(unsigned _BitInt(64)) == 8, "u64");
                extern unsigned long fetch(unsigned long *p);
                unsigned long main(void) {
                    char buf[24];
                    unsigned long x = __builtin_object_size(buf + 2, 1);
                    return fetch(&x);
                }
            """,
            "callee": """
                unsigned long fetch(unsigned long *p) {
                    return ((unsigned long)p & (1UL << 127)) | *p;
                }
            """
        }
        jar = ["java", "-jar", ROOT / "nbit.jar"]
        with tempfile.TemporaryDirectory() as folder:
            tmp = Path(folder)
            objects = []
            for key, text in sources.items():
                src = tmp / (key + ".c")
                src.write_text(text)
                ir = subprocess.check_output([ROOT / "build/nbit-clang", src], text=True)
                self.assertIn('target triple = "nbit-unknown-none"', ir)
                self.assertIn('E-p:128:128', ir)
                asm = tmp / (key + ".vasm")
                asm.write_text(Backend(128, native=True).compile(ir, True))
                obj = tmp / (key + ".o")
                subprocess.run(jar + ["obj128", asm, obj], check=True)
                objects.append(obj)
            entry = tmp / "start.o"
            image = tmp / "test.nimg"
            subprocess.run(jar + ["obj128", ROOT / "native128/probe/start.vasm", entry], check=True)
            subprocess.run(jar + ["link128", image, entry, *objects], check=True)
            result = subprocess.check_output(jar + ["boot128", image], text=True)
            self.assertIn(f"R4 (unsigned) = {(1 << 127) + 22}\n", result)

    def test_reject_foreign_ir(self):
        with self.assertRaisesRegex(ValueError, "nBit Clang IR"):
            Backend(128, native=True).compile('target triple = "arm64-apple-darwin"')


if __name__ == "__main__":
    unittest.main()

"""Integration checks using the real Java assembler and emulator."""
import subprocess
import tempfile
import unittest
from pathlib import Path

from backend import Backend, layout

ROOT = Path(__file__).resolve().parents[1]


def run(bits, ir, optimize=False):
    assembly = Backend(bits).compile(ir, optimize)
    with tempfile.TemporaryDirectory() as tmp:
        src = Path(tmp) / "guest.vasm"
        src.write_text(assembly)
        out = subprocess.check_output(["java", "-jar", ROOT / "nbit.jar", "word-run", src],
                                      text=True)
    return int(out.split("R4 (unsigned) = ")[1])


class TargetTests(unittest.TestCase):
    def test_words(self):
        ir = (ROOT / "examples/word.ll.in").read_text()
        for n in (16, 24, 32, 64, 80, 96, 128, 192, 256, 512, 1024):
            for opt in (False, True):
                with self.subTest(bits=n, optimize=opt):
                    address = run(n, ir, opt)
                    self.assertEqual(address, (3 << (n-2)) - 3*(n//8))

    def test_loop(self):
        ir = (ROOT / "examples/loop.ll.in").read_text()
        for n in (16, 72, 128, 256):
            self.assertEqual(run(n, ir), 720)

    def test_casts(self):
        ir = """define i@BITS@ @main() {
          %x = add i8 255, 2
          %y = shl i8 %x, 7
          %z = ashr i8 %y, 1
          %less = icmp slt i8 %z, 0
          %v = select i1 %less, i8 %z, i8 42
          %r = sext i8 %v to i@BITS@
          ret i@BITS@ %r
        }"""
        for n in (24, 96, 256):
            self.assertEqual(run(n, ir), (1 << n) - 64)

    def test_rejections(self):
        for n in (0, 8, 17, 65536):
            with self.assertRaises(ValueError):
                layout(n)
        for source in ('target datalayout = "e-p:64:64"\ndefine i16 @main(){ ret i16 0 }',
                       'define i128 @main(){ ret i128 0 }',
                       'define i32 @main(){ %x = udiv i32 7, 2 ret i32 %x }'):
            with self.assertRaises(ValueError):
                Backend(64).compile(source)


if __name__ == "__main__":
    unittest.main()

#!/usr/bin/env python3
"""Verify the shell's OSC 52 output through a controlling PTY."""
import base64
import errno
import os
import pathlib
import pty
import shutil
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parents[2] / "app/src/main/assets/compat-v4/termux-clipboard-copy"


class ClipboardCopyTest(unittest.TestCase):
    def copy_to_pty(self, payload):
        with tempfile.TemporaryDirectory() as directory:
            prefix = pathlib.Path(directory)
            (prefix / "bin").mkdir()
            (prefix / "tmp").mkdir()
            (prefix / "input").write_bytes(payload)
            for name in ("mktemp", "rm", "head", "wc", "base64"):
                (prefix / "bin" / name).symlink_to(shutil.which(name))
            pid, master = pty.fork()
            if pid == 0:
                source = os.open(prefix / "input", os.O_RDONLY)
                os.dup2(source, 0)
                os.close(source)
                os.execve("/bin/sh", ["sh", str(SCRIPT)], dict(os.environ, PREFIX=str(prefix)))
            output = bytearray()
            try:
                while True:
                    try:
                        data = os.read(master, 65536)
                    except OSError as error:
                        if error.errno != errno.EIO:
                            raise
                        break
                    if not data:
                        break
                    output.extend(data)
            finally:
                os.close(master)
                _, status = os.waitpid(pid, 0)
            self.assertEqual([], list((prefix / "tmp").iterdir()))
            return os.waitstatus_to_exitcode(status), bytes(output)

    def test_encodes_utf8_and_keeps_final_newlines(self):
        payload = "texto con ñ\nsegunda línea\n".encode()
        status, output = self.copy_to_pty(payload)
        self.assertEqual(0, status)
        self.assertEqual(b"\x1b]52;c;" + base64.b64encode(payload) + b"\x07", output)

    def test_over_limit_never_emits_an_osc_sequence(self):
        status, output = self.copy_to_pty(b"a" * 65537)
        self.assertEqual(1, status)
        self.assertIn(b"65536 bytes", output)
        self.assertNotIn(b"\x1b]52;", output)


if __name__ == "__main__":
    unittest.main()

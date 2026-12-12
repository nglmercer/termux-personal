import os
from pathlib import Path
import shlex
import select
import shutil
import socket
import stat
import subprocess
import tempfile
import unittest

HELPER = Path(__file__).resolve().parents[2] / "app/src/main/assets/compat-v2/termux-audio-v5"

PULSE = r"""#!/bin/sh
set -eu
printf '%s\n' "$@" >> "$TRACE/pulse"
if [ -e "$TRACE/fail-output" ]; then exit 1; fi
if [ -e "/proc/$$/fd/8" ] || [ -e "/proc/$$/fd/9" ]; then exit 3; fi
touch "$TRACE/running"
"""

PACTL = r"""#!/bin/sh
set -eu
[ "$1" = "--server=unix:$TERMUX_APP__FILES_DIR/termux-audio/native" ] || exit 9
[ "$PULSE_RUNTIME_PATH" = "$TERMUX_APP__FILES_DIR/termux-audio" ] || exit 9
if [ -e "/proc/$$/fd/8" ] || [ -e "/proc/$$/fd/9" ]; then exit 3; fi
shift
printf '%s\n' "$*" >> "$TRACE/pactl"
[ -f "$TRACE/running" ] || exit 1
case "$*" in
    'info') ;;
    'list short sinks')
        printf '1\ttermux_output\tmodule-sles-sink.c\n' ;;
    'list short sources')
        printf '1\ttermux_output.monitor\tmodule-sles-sink.c\n'
        if [ -f "$TRACE/mic" ]; then printf '2\ttermux_mic\tmodule-sles-source.c\n'; fi ;;
    'list short modules')
        printf '1\tmodule-native-protocol-unix\tsocket=test\n3\tmodule-sles-sink\tsink_name=termux_output\n'
        if [ -f "$TRACE/mic" ]; then printf '4\tmodule-sles-source\tsource_name=termux_mic channels=1 rate=48000\n'; fi ;;
    'load-module module-sles-source source_name=termux_mic channels=1 rate=48000')
        if [ -f "$TRACE/deny-mic" ]; then exit 1; fi
        touch "$TRACE/mic"
        if [ -f "$TRACE/fail-after-open" ]; then exit 1; fi
        printf '4\n' ;;
    'unload-module 4')
        if [ -f "$TRACE/fail-unload" ]; then exit 1; fi
        rm -f "$TRACE/mic" ;;
    'set-default-source termux_mic') test -f "$TRACE/mic" ;;
    'exit') rm -f "$TRACE/mic" "$TRACE/running" "$TERMUX_APP__FILES_DIR/termux-audio/native" ;;
    *) exit 8 ;;
esac
"""


@unittest.skipUnless(shutil.which("flock") and shutil.which("timeout"), "needs flock and timeout")
class TermuxAudioTest(unittest.TestCase):
    def setUp(self):
        self.scratch = tempfile.TemporaryDirectory(prefix="audio-", dir="/tmp")
        self.addCleanup(self.scratch.cleanup)
        self.files = Path(self.scratch.name)
        self.runtime = self.files / "termux-audio"
        self.socket = self.runtime / "native"
        self.bin = self.files / "usr" / "bin"
        self.bin.mkdir(parents=True)
        self.trace = self.files / "trace"
        self.trace.mkdir()
        self.env = dict(os.environ, PREFIX=str(self.bin.parent), TERMUX_APP__FILES_DIR=str(self.files),
                        TRACE=str(self.trace), PULSE_SERVER="tcp:203.0.113.1",
                        PULSE_RUNTIME_PATH="/outside", PULSE_STATE_PATH="/outside")
        for name, body in (("pactl", PACTL), ("pulseaudio", PULSE)):
            target = self.bin / name
            target.write_text(body)
            target.chmod(0o700)
        for name in ("flock", "timeout"):
            (self.bin / name).symlink_to(shutil.which(name))

    def seed_endpoint(self):
        self.runtime.mkdir(mode=0o700, exist_ok=True)
        s = socket.socket(socket.AF_UNIX)
        self.addCleanup(s.close)
        s.bind(str(self.socket))

    def invoke(self, cmd, *, check=True):
        return subprocess.run(["sh", str(HELPER), cmd], env=self.env, check=check,
                              capture_output=True, text=True, timeout=20, input="")

    def lease(self):
        process = subprocess.Popen(["sh", str(HELPER), "mic-session"], env=self.env, stdin=subprocess.PIPE,
                                   stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        def cleanup():
            if process.poll() is None:
                process.terminate()
                process.wait(timeout=20)
            for stream in (process.stdin, process.stdout, process.stderr):
                if stream is not None:
                    stream.close()
        self.addCleanup(cleanup)
        self.assertTrue(select.select([process.stdout], [], [], 8)[0], "mic did not report readiness")
        self.assertEqual(process.stdout.readline(), "microphone=on\n")
        return process

    def test_idle_status_stop_and_shell_env_have_no_side_effects(self):
        self.assertEqual(self.invoke("status").stdout, "output=off\nmicrophone=off\n")
        self.invoke("stop")
        env = self.invoke("env").stdout.strip()
        self.assertEqual(shlex.split(env), ["export", f"PULSE_SERVER=unix:{self.socket}"])
        self.assertFalse(self.runtime.exists())

    def test_mic_release_without_packages_does_not_prevent_dictation(self):
        self.runtime.mkdir(mode=0o700)
        (self.bin / "pactl").unlink()
        result = self.invoke("mic-off")
        self.assertEqual(result.returncode, 0)
        self.assertFalse((self.trace / "pactl").exists())

    def test_output_uses_only_private_local_server_and_is_idempotent(self):
        self.seed_endpoint()
        self.assertEqual(self.invoke("start").stdout, "output=on\n")
        self.invoke("start")
        pa = (self.trace / "pulse").read_text().splitlines()
        self.assertEqual(pa.count("--start"), 1)
        self.assertIn("-n", pa)
        self.assertIn(f"--load=module-native-protocol-unix socket={self.socket}", pa)
        self.assertIn("--load=module-sles-sink sink_name=termux_output", pa)
        self.assertIn("--load=module-suspend-on-idle timeout=0", pa)
        self.assertNotIn("tcp", " ".join(pa))
        self.assertEqual(self.invoke("status").stdout, "output=on\nmicrophone=off\n")
        self.invoke("stop")
        self.invoke("stop")
        self.assertFalse(self.socket.exists())

    def test_unresponsive_socket_has_a_recoverable_status(self):
        self.seed_endpoint()
        self.assertEqual(self.invoke("status").stdout, "output=unavailable\nmicrophone=off\n")
        self.assertEqual(self.invoke("start").stdout, "output=on\n")
        self.assertEqual(self.invoke("status").stdout, "output=on\nmicrophone=off\n")

    def test_microphone_lease_ignores_monitor_and_releases_on_eof(self):
        self.seed_endpoint()
        process = self.lease()
        self.assertEqual(self.invoke("status").stdout, "output=on\nmicrophone=on\n")
        another = self.invoke("mic-session", check=False)
        self.assertNotEqual(another.returncode, 0)
        self.assertIn("active microphone session", another.stderr)
        process.stdin.close()
        self.assertEqual(process.wait(timeout=20), 0)
        self.assertEqual(self.invoke("status").stdout, "output=on\nmicrophone=off\n")
        trace = (self.trace / "pactl").read_text()
        self.assertEqual(trace.count("load-module module-sles-source"), 1)
        self.assertIn("set-default-source termux_mic", trace)
        self.assertIn("unload-module 4", trace)

    def test_denied_microphone_keeps_output_working(self):
        self.seed_endpoint()
        (self.trace / "deny-mic").touch()
        failure = self.invoke("mic-session", check=False)
        self.assertNotEqual(failure.returncode, 0)
        self.assertIn("Grant microphone permission", failure.stderr)
        self.assertEqual(self.invoke("status").stdout, "output=on\nmicrophone=off\n")

    def test_agent_runner_uses_local_hardware_source_and_preserves_arguments(self):
        self.seed_endpoint()
        self.invoke("start")
        cmd = ["sh", str(HELPER), "run", "--", "sh", "-c",
               'printf "%s\\n" "$PULSE_SERVER" "$PULSE_SINK" "$PULSE_SOURCE" "$1"; exit 37',
               "agent", "arg with spaces; $(not run)"]
        result = subprocess.run(cmd, env=self.env, text=True, capture_output=True, timeout=8)
        self.assertEqual(result.returncode, 37)
        self.assertEqual(result.stdout.splitlines(),
                         [f"unix:{self.socket}", "termux_output", "termux_mic", "arg with spaces; $(not run)"])
        self.assertEqual(self.invoke("status").stdout, "output=on\nmicrophone=off\n")
        self.assertNotIn("load-module module-sles-source", (self.trace / "pactl").read_text())

    def test_agent_runner_cannot_start_capture_or_run_without_a_server(self):
        result = subprocess.run(["sh", str(HELPER), "run", "--", "printf", "not executed"],
                                env=self.env, text=True, capture_output=True, timeout=8)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Start audio from Termux first", result.stderr)
        self.assertEqual(result.stdout, "")
        self.assertFalse(self.runtime.exists())

    def test_open_failure_after_creation_does_not_leave_mic_enabled(self):
        self.seed_endpoint()
        (self.trace / "fail-after-open").touch()
        failure = self.invoke("mic-session", check=False)
        self.assertNotEqual(failure.returncode, 0)
        self.assertEqual(self.invoke("status").stdout, "output=on\nmicrophone=off\n")
        self.assertIn("unload-module 4", (self.trace / "pactl").read_text())

    def test_unload_failure_falls_back_to_stopping_only_private_daemon(self):
        self.seed_endpoint()
        process = self.lease()
        (self.trace / "fail-unload").touch()
        process.stdin.close()
        self.assertEqual(process.wait(timeout=20), 0)
        self.assertFalse(self.socket.exists())
        self.assertEqual(self.invoke("status").stdout, "output=off\nmicrophone=off\n")

    def test_refuses_symlink_and_nonprivate_directory(self):
        self.runtime.symlink_to(self.trace, target_is_directory=True)
        result = self.invoke("start", check=False)
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(list(self.trace.iterdir()))
        self.runtime.unlink()
        self.runtime.mkdir()
        self.runtime.chmod(stat.S_IRWXU | stat.S_IRGRP)
        result = self.invoke("start", check=False)
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(list(self.trace.iterdir()))

    def test_output_failure_is_not_mistaken_for_working_sound(self):
        (self.trace / "fail-output").touch()
        result = self.invoke("start", check=False)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("real Android audio output", result.stderr)
        self.assertEqual(self.invoke("status").stdout, "output=off\nmicrophone=off\n")


if __name__ == "__main__":
    unittest.main()

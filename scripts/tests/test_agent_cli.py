#!/usr/bin/env python3
"""Exercise the app's shell entry point using an isolated package and launcher fixture."""
import hashlib
import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parents[2] / "app/src/main/assets/compat-v4/termux-agent-cli"


class AgentCliTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = pathlib.Path(self.temp.name)
        self.prefix = self.root / "Termux prefix"
        self.bin = self.prefix / "bin"
        self.bin.mkdir(parents=True)
        (self.prefix / "tmp").mkdir()
        (self.prefix / "etc/tls").mkdir(parents=True)
        self.home = self.root / "home"
        (self.home / ".local/bin").mkdir(parents=True)
        self.compat = self.root / "compat-v3"
        self.compat.mkdir()
        self.exe(self.compat / "termux-glibc-run", 'printf "%s\\n" adapter >> "$TRACE"')
        self.exe(self.compat / "termux-muse-run", 'exit 0')
        shim = self.root / "glibc-exec.so"
        shim.touch()
        self.trace = self.root / "commands"
        self.env = dict(os.environ, PREFIX=str(self.prefix), TERMUX_APP__FILES_DIR=str(self.root),
                        TERMUX_GLIBC_EXEC=str(shim), HOME=str(self.home),
                        PATH=f"{self.bin}:/bin:/usr/bin", TRACE=str(self.trace))
        self.env.pop("SSL_CERT_FILE", None)
        for name in ("true", "awk", "timeout", "flock", "mktemp", "cp", "sha256sum", "rm", "bash"):
            (self.bin / name).symlink_to(shutil.which(name))
        self.exe(self.bin / "dpkg", 'printf "%s\\n" "${FIXTURE_ABI:-aarch64}"')
        self.exe(self.bin / "dpkg-query", '''
            [ -f "$PREFIX/native-installed" ] || exit 1
            case "$2" in
                *Status*) printf "install ok installed" ;;
                *Version*) printf "2.5.0" ;;
            esac''')
        self.exe(self.bin / "apt-cache", '''
            if [ -f "$PREFIX/indexes" ]; then
                printf "  Candidate: 2.5.0\\n"
            elif [ "${STALE_CANDIDATE:-no}" = yes ]; then
                printf "  Candidate: 2.4.0\\n"
            else
                printf "  Candidate: (none)\\n"
            fi''')
        self.exe(self.bin / "apt-get", '''
            printf '%s\\n' "$*" >> "$TRACE"
            case " $* " in
                *" update "*) touch "$PREFIX/indexes" ;;
                *" opencode=2.5.0 "*) cp "$PREFIX/opencode-fixture" "$PREFIX/bin/opencode"; touch "$PREFIX/native-installed" ;;
                *" proot "*) [ "${FAIL_MUSE_APT:-no}" = no ] || exit 1
                    cp "$PREFIX/proot-fixture" "$PREFIX/bin/proot"
                    touch "$PREFIX/etc/tls/cert.pem" "$PREFIX/etc/resolv.conf" "$PREFIX/etc/hosts" ;;
                *) exit 1 ;;
            esac''')
        self.exe(self.prefix / "opencode-fixture", 'printf "%s\\n" "opencode $*" >> "$TRACE"; echo "2.5.0"')
        self.exe(self.prefix / "proot-fixture", 'exit 0')

    @staticmethod
    def exe(path, body):
        path.write_text("#!/bin/sh\n" + body + "\n")
        path.chmod(0o700)

    def invoke(self, *args, **env):
        return subprocess.run(["/bin/sh", str(SCRIPT), *args], env=dict(self.env, **env),
                              cwd=self.home, capture_output=True, text=True, timeout=10)

    def calls(self):
        return self.trace.read_text().splitlines() if self.trace.exists() else []

    def test_opencode_refreshes_then_installs_the_exact_candidate_and_reuses_it(self):
        shadow = self.home / ".local/bin/opencode"
        self.exe(shadow, 'exit 99')
        path = f"{shadow.parent}:{self.env['PATH']}"
        first = self.invoke("install", "opencode", PATH=path)
        self.assertEqual(first.returncode, 0, first.stderr)
        self.assertIn(str(shadow), first.stdout)
        self.assertEqual(self.calls()[:2], [
            "-o DPkg::Lock::Timeout=60 update",
            "-o DPkg::Lock::Timeout=60 install -y opencode=2.5.0",
        ])
        self.trace.unlink()
        self.assertEqual(0, self.invoke("install", "opencode", PATH=path).returncode)
        self.assertTrue(all(call.startswith("opencode ") for call in self.calls()))
        run = self.invoke("run", "opencode", "run", "an argument with spaces", PATH=path)
        self.assertEqual(0, run.returncode, run.stderr)
        self.assertEqual("opencode run an argument with spaces", self.calls()[-1])

    def test_open_code_re_resolves_a_candidate_removed_from_the_mirror(self):
        result = self.invoke("install", "opencode", STALE_CANDIDATE="yes")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.calls()[:3], [
            "-o DPkg::Lock::Timeout=60 install -y opencode=2.4.0",
            "-o DPkg::Lock::Timeout=60 update",
            "-o DPkg::Lock::Timeout=60 install -y opencode=2.5.0",
        ])

    def test_repair_reinstalls_the_broken_registered_open_code_package(self):
        (self.prefix / "native-installed").touch()
        (self.prefix / "indexes").touch()
        self.exe(self.bin / "opencode", "exit 1")
        result = self.invoke("repair", "opencode")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("-o DPkg::Lock::Timeout=60 install -y --reinstall opencode=2.5.0", self.calls())

    def test_unsupported_abi_and_unmanaged_binary_do_not_trigger_apt(self):
        self.exe(self.bin / "opencode", "exit 1")
        result = self.invoke("install", "opencode", FIXTURE_ABI="arm")
        self.assertIn("no supported installation path", result.stderr)
        result = self.invoke("install", "opencode")
        self.assertIn("unmanaged file", result.stderr)
        self.assertEqual([], self.calls())

    def test_muse_supports_first_run_with_missing_proot_and_a_package_retry(self):
        muse = self.home / ".local/bin/muse"
        self.exe(muse, 'printf "%s\\n" "muse $*" >> "$TRACE"; printf "%s\\n" "1.4.28"')
        failed = self.invoke("install", "muse", FAIL_MUSE_APT="yes")
        self.assertNotEqual(failed.returncode, 0)
        self.assertIn("Cannot install Muse runtime dependencies", failed.stderr)
        self.assertIn("-o DPkg::Lock::Timeout=60 update", self.calls())
        self.assertFalse(any(call.startswith("muse ") for call in self.calls()))
        success = self.invoke("install", "muse")
        self.assertEqual(success.returncode, 0, success.stderr)
        self.assertLess(self.calls().index("adapter"), self.calls().index("muse --help"))
        self.assertIn("muse --version", self.calls())
        self.trace.unlink()
        success = self.invoke("install", "muse")
        self.assertEqual(success.returncode, 0, success.stderr)
        self.assertFalse(any("install -y" in call for call in self.calls()))

    def test_opencode_normal_entry_point_preserves_exit_status_and_can_be_retried(self):
        self.exe(self.prefix / "opencode-fixture", """
            case "$*" in
                --version) echo 2.5.0; exit ;;
                --help) exit ;;
            esac
            [ "$#" -eq 0 ] && [ "$OPENCODE_DISABLE_AUTOUPDATE" = true ] || exit 91
            printf "%s\n" 'opencode normal launch' >> "$TRACE"
            exit "${FIXTURE_START_EXIT:-0}"
        """)
        self.assertNotEqual(0, self.invoke("run", "opencode").returncode)
        self.assertEqual([], self.calls())
        setup = self.invoke("install", "opencode")
        self.assertEqual(0, setup.returncode, setup.stderr)
        self.assertNotIn("opencode normal launch", self.calls())
        failed = self.invoke("run", "opencode", FIXTURE_START_EXIT="17")
        self.assertEqual(17, failed.returncode, failed.stderr)
        self.assertEqual(1, self.calls().count("opencode normal launch"))
        retried = self.invoke("run", "opencode")
        self.assertEqual(0, retried.returncode, retried.stderr)
        self.assertEqual(2, self.calls().count("opencode normal launch"))

    def test_muse_normal_entry_point_reaches_the_versioned_program_via_the_real_adapters(self):
        # Replace only the Android shebang for the two shipped adapters. The fake vendor
        # launcher models the exec shim's handoff, while the PRoot fixture checks the
        # actual Linux-root mappings before running the harmless versioned program.
        for name in ("termux-muse-run", "termux-glibc-run"):
            asset = SCRIPT.parent.parent / "compat-v3" / name
            self.exe(self.compat / name, asset.read_text().split("\n", 1)[1])
        self.exe(self.home / ".local/bin/muse", """
            exec "$TERMUX_APP__FILES_DIR/compat-v3/termux-muse-run" "$HOME/.local/bin/muse-bin-1.4.28" "$@"
        """)
        self.exe(self.home / ".local/bin/muse-bin-1.4.28", """
            [ "$TERMUX_MUSE_NATIVE" = 1 ] || exit 90
            case "$*" in
                --version) echo 1.4.28; exit ;;
                --help) [ "$FIXTURE_IN_PROOT" = 1 ]; exit ;;
            esac
            [ "$#" -eq 0 ] && [ "$FIXTURE_IN_PROOT" = 1 ] || exit 91
            printf "%s\n" 'muse normal launch' >> "$TRACE"
            exit "${FIXTURE_START_EXIT:-0}"
        """)
        self.exe(self.prefix / "proot-fixture", """
            [ "$1" = -r ] && [ -d "$2" ] && [ "$3" = -w ] && [ "$4" = "$HOME" ] || exit 92
            shift 4
            while [ "$1" = -b ]; do
                case "$2" in
                    "$PREFIX/etc/resolv.conf:/etc/resolv.conf") resolver=yes ;;
                    "$PREFIX/etc/hosts:/etc/hosts") hosts=yes ;;
                    "$PREFIX/etc/tls/cert.pem:/etc/ssl/certs/ca-certificates.crt") ca=yes ;;
                esac
                shift 2
            done
            [ "$resolver" = yes ] && [ "$hosts" = yes ] && [ "$ca" = yes ] || exit 93
            export FIXTURE_IN_PROOT=1
            exec "$@"
        """)
        absent = self.invoke("run", "muse")
        self.assertNotEqual(0, absent.returncode)
        self.assertIn("Run install muse", absent.stderr)
        self.assertEqual([], self.calls())
        failed_setup = self.invoke("install", "muse", FAIL_MUSE_APT="yes")
        self.assertNotEqual(0, failed_setup.returncode)
        self.assertFalse((self.bin / "proot").exists())
        setup = self.invoke("install", "muse")
        self.assertEqual(0, setup.returncode, setup.stderr)
        self.assertNotIn("muse normal launch", self.calls())
        failed_start = self.invoke("run", "muse", FIXTURE_START_EXIT="19")
        self.assertEqual(19, failed_start.returncode, failed_start.stderr)
        self.assertEqual(1, self.calls().count("muse normal launch"))
        retried = self.invoke("run", "muse")
        self.assertEqual(0, retried.returncode, retried.stderr)
        self.assertEqual(2, self.calls().count("muse normal launch"))
        self.assertEqual([], list((self.prefix / "tmp").glob("termux-glibc-root.*")))

    def test_muse_executes_only_a_checksum_verified_local_installer(self):
        installer = self.root / "official installer fixture"
        self.exe(installer, '''
            printf "%s\\n" "installer" >> "$TRACE"
            printf "%s\\n" "#!/bin/sh" "echo 1.4.28" > "$HOME/.local/bin/muse"
            chmod 700 "$HOME/.local/bin/muse"
        ''')
        failed = self.invoke("install", "muse", str(installer), "0" * 64)
        self.assertNotEqual(failed.returncode, 0)
        self.assertIn("SHA-256 mismatch", failed.stderr)
        self.assertNotIn("installer", self.calls())
        digest = hashlib.sha256(installer.read_bytes()).hexdigest()
        result = self.invoke("install", "muse", str(installer), digest)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(1, self.calls().count("installer"))
        self.assertEqual([], list((self.prefix / "tmp").glob("termux-muse.*")))


if __name__ == "__main__":
    unittest.main()

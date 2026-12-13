"""Run a temporary project through the packaged CLI and the ADB Python SDK."""

import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import subprocess
import sys
from uuid import uuid4

from termux_personal import TaskPreset, TermuxClient


ADAPTER = Path(__file__).resolve().parents[3] / "tools/termux-control/python/termux-adb"
SHELL = "/data/data/com.termux/files/usr/bin/sh"
TEST = b'if [ "$(cat value.txt)" != ready ]; then printf "unexpected value\\n" >&2; exit 7; fi\nprintf "test passed\\n"\n'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("-s", "--serial", help="ADB device serial")
    args = parser.parse_args()
    adapter = [sys.executable, str(ADAPTER), *(["-s", args.serial] if args.serial else [])]
    subprocess.run(adapter + ["exec", 'test -x "$PREFIX/bin/termux-control"'], check=True, timeout=15)

    def cli(*parts):
        return subprocess.check_output(adapter + ["ipc", *parts], timeout=15)

    project = "termux-control-e2e-" + uuid4().hex
    value = project + "/value.txt"
    test_file = project + "/test.sh"
    with TermuxClient.connect_adb(serial=args.serial) as client, ExitStack() as cleanup:
        files, workspaces, jobs = client.files, client.workspaces, client.jobs
        files.mkdir("home", project)
        cleanup.callback(files.delete, "home", project)
        original, _ = files.upload("home", value, b"before\n")
        cleanup.callback(files.delete, "home", value)
        files.upload("home", test_file, TEST)
        cleanup.callback(files.delete, "home", test_file)
        task = TaskPreset("test", "Project tests", SHELL, ["test.sh"], 0)
        workspace = workspaces.create(project, "home", project, [task])
        cleanup.callback(workspaces.remove, workspace.id)
        assert workspaces.get(workspace.id).path == project

        def run_tests(expected_code, stdout, stderr):
            reply = json.loads(cli("workspaces", "run", workspace.id, task.id))
            job_id = reply["result"]["job"]["id"]
            result = jobs.wait(job_id, timeout=15)
            assert (result.state, result.exit_code) == ("exited", expected_code), result
            assert cli("jobs", "logs", job_id, "--stream", "stdout") == stdout
            assert cli("jobs", "logs", job_id, "--stream", "stderr") == stderr
            print(f"Workspace test exited {result.exit_code}; stdout={stdout!r}, stderr={stderr!r}")

        run_tests(7, b"", b"unexpected value\n")
        files.upload("home", value, b"ready\n", if_revision=original.revision)
        assert files.read("home", value).data == b"ready\n"
        run_tests(0, b"test passed\n", b"")


if __name__ == "__main__":
    main()

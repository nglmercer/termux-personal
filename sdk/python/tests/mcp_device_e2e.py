"""Exercise the installed MCP server through stdio and a real Termux device."""

import argparse
import asyncio
from contextlib import ExitStack
from uuid import uuid4

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client

from termux_personal import TaskPreset, TermuxClient


SHELL = "/data/data/com.termux/files/usr/bin/sh"
SLEEP = "/data/data/com.termux/files/usr/bin/sleep"


async def check(server, serial, workspace_id):
    params = StdioServerParameters(command=server, args=["--adb", serial, "--workspace", workspace_id])
    async with stdio_client(params) as (reader, writer), ClientSession(reader, writer) as session:
        await session.initialize()
        names = {tool.name for tool in (await session.list_tools()).tools}
        assert {"list_workspaces", "read_file", "write_file", "run_task", "get_job", "cancel_job"} <= names

        async def call(tool, **arguments):
            result = await session.call_tool(tool, arguments)
            assert not result.isError, result.content
            assert result.structuredContent is not None
            return result.structuredContent

        assert (await call("status"))["ready"]
        projects = (await call("list_workspaces"))["workspaces"]
        assert [project["id"] for project in projects] == [workspace_id]
        workspace = {"workspace_id": workspace_id}
        entries = (await call("list_files", **workspace))["entries"]
        assert [entry["path"] for entry in entries] == ["value.txt"]
        original = await call("read_file", path="value.txt", **workspace)
        assert original["text"] == "before\n"
        outside = await session.call_tool("read_file", {**workspace, "path": "../value.txt"})
        assert outside.isError
        wrong_project = await session.call_tool("list_files", {"workspace_id": "ws_0000000000000000"})
        assert wrong_project.isError

        tasks = (await call("list_tasks", **workspace))["tasks"]
        assert {task["id"] for task in tasks} == {"test", "sleep"}

        async def run_test(exit_code, stdout, stderr):
            job = await call("run_task", task_id="test", **workspace)
            result = await call("get_job", job_id=job["id"], wait_seconds=15)
            assert result["state"] == "exited", result
            assert result["exit_code"] == exit_code, result
            assert result["stdout"]["text"] == stdout and result["stderr"]["text"] == stderr, result

        await run_test(7, "", "unexpected value\n")
        await call("write_file", path="value.txt", text="ready\n", revision=original["revision"], **workspace)
        stale_edit = await session.call_tool(
            "write_file", {**workspace, "path": "value.txt", "text": "stale\n", "revision": original["revision"]},
        )
        assert stale_edit.isError
        await run_test(0, "test passed\n", "")

        job = await call("run_task", task_id="sleep", **workspace)
        assert (await call("cancel_job", job_id=job["id"]))["accepted"]
        result = await call("get_job", job_id=job["id"], wait_seconds=15)
        assert result["state"] == "cancelled", result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial", help="Authorized ADB device serial")
    parser.add_argument("--server", default="termux-mcp", help="MCP executable to test")
    args = parser.parse_args()
    project = "termux-mcp-e2e-" + uuid4().hex
    path = project + "/value.txt"

    def delete_file(relative_path):
        with TermuxClient.connect_adb(serial=args.serial) as client:
            client.files.delete("home", relative_path)

    def remove_workspace(workspace_id):
        with TermuxClient.connect_adb(serial=args.serial) as client:
            client.workspaces.remove(workspace_id)

    with ExitStack() as cleanup:
        with TermuxClient.connect_adb(serial=args.serial) as client:
            client.files.mkdir("home", project)
            cleanup.callback(delete_file, project)
            client.files.upload("home", path, b"before\n")
            cleanup.callback(delete_file, path)
            tasks = [
                TaskPreset("test", "Project tests", SHELL,
                           ["-c", 'if [ "$(cat value.txt)" = "ready" ]; then echo "test passed"; '
                                  'else echo "unexpected value" >&2; exit 7; fi'], 0),
                TaskPreset("sleep", "Long-running task", SLEEP, ["25"], 30000),
            ]
            workspace = client.workspaces.create("MCP device smoke test", "home", project, tasks)
            cleanup.callback(remove_workspace, workspace.id)
        asyncio.run(check(args.server, args.serial, workspace.id))
    print("MCP device test passed: discovery, project scope, revision-safe edit, task output and cancellation.")


if __name__ == "__main__":
    main()

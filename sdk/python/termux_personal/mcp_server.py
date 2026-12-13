"""Provider-independent MCP tools for a Termux Personal workspace."""

from __future__ import annotations

import argparse
import asyncio
from contextlib import contextmanager
from dataclasses import asdict
import os
from pathlib import PurePosixPath
import time
from typing import Any

from .client import TermuxClient
from .errors import ControlError, TransportError
from .jobs import JobWaitTimeoutError, TERMINAL


MAX_TEXT_BYTES = 256 * 1024
LOG_WINDOW = 8192
SOCKET_NAME = "control-ipc/control.sock"


def connect_adb(serial, **options):
    """Recover a transient ADB disconnect before issuing any tool request."""
    for delay in (0.4, 1.0):
        try:
            return TermuxClient.connect_adb(serial=serial, **options)
        except TransportError:
            time.sleep(delay)
    return TermuxClient.connect_adb(serial=serial, **options)


def workspace_path(workspace, path, *, directory=False):
    if path == "" and directory:
        return workspace.path
    if "\x00" in path or "\\" in path or any(part in ("", ".", "..") for part in path.split("/")):
        raise ValueError("Use a path relative to the workspace, such as src/main.py")
    return str(PurePosixPath(workspace.path) / path)


class WorkspaceTools:
    def __init__(self, connect, workspace_id=None, transport="local"):
        self.connect = connect
        self.workspace_id = workspace_id
        self.transport = transport

    @contextmanager
    def client(self):
        try:
            with self.connect() as client:
                yield client
        except ControlError as exc:
            if getattr(exc, "outcome_unknown", False):
                raise ValueError(f"{exc}. The outcome is unknown. Check current state before retrying.") from exc
            raise

    def scope(self, workspace_id):
        if not workspace_id or (self.workspace_id and self.workspace_id != workspace_id):
            raise ValueError("This operation needs a workspace exposed by this connection")

    def workspace(self, client, workspace_id):
        self.scope(workspace_id)
        workspace = client.workspaces.get(workspace_id)
        if not workspace.available:
            raise ValueError("The workspace directory is unavailable on the device")
        return workspace

    def status(self) -> dict[str, Any]:
        """Check the Termux connection and its currently granted capabilities."""
        try:
            with self.client() as client:
                methods = client.capabilities()["methods"]
        except TransportError as exc:
            hint = "Check that Local control is enabled in Termux."
            if self.transport == "adb":
                hint += " Check ADB authorization and that termux-control is installed on the phone."
            return {"ready": False, "transport": self.transport, "error": str(exc), "hint": hint}
        return {"ready": True, "transport": self.transport, "workspace_id": self.workspace_id, "methods": methods}

    def list_workspaces(self) -> dict[str, Any]:
        """List configured phone projects. Use the returned workspace ID in the other tools."""
        with self.client() as client:
            if self.workspace_id:
                workspaces = [client.workspaces.get(self.workspace_id)]
                active_id = None
            else:
                workspaces, active_id = client.workspaces.list()
        return {
            "workspaces": [{"id": ws.id, "name": ws.name, "available": ws.available} for ws in workspaces],
            "active_workspace_id": active_id,
        }

    def list_files(self, workspace_id: str, path: str = "", cursor: int | None = None) -> dict[str, Any]:
        """List one page of a workspace directory. Use an empty path for the project root."""
        with self.client() as client:
            workspace = self.workspace(client, workspace_id)
            entries, next_cursor = client.files.list(
                workspace.root_id, path=workspace_path(workspace, path, directory=True), cursor=cursor, limit=100,
            )
        return {
            "entries": [{**asdict(entry), "path": f"{path}/{entry.name}" if path else entry.name} for entry in entries],
            "next_cursor": next_cursor,
        }

    def read_file(self, workspace_id: str, path: str) -> dict[str, Any]:
        """Read a UTF-8 file up to 256 KiB and get its revision for a subsequent edit."""
        with self.client() as client:
            workspace = self.workspace(client, workspace_id)
            full_path = workspace_path(workspace, path)
            entry = client.files.stat(workspace.root_id, full_path)
            if entry.type != "file" or entry.size is None or entry.size > MAX_TEXT_BYTES:
                raise ValueError("Expected a regular UTF-8 file of at most 256 KiB")
            content = bytearray()
            while True:
                chunk = client.files.read(workspace.root_id, full_path, offset=len(content))
                if chunk.revision != entry.revision:
                    raise ValueError("The file changed while it was being read. Read it again before editing.")
                content.extend(chunk.data)
                if len(content) > MAX_TEXT_BYTES or (not chunk.eof and not chunk.data):
                    raise ValueError("Unable to read the file within the 256 KiB limit")
                if chunk.eof:
                    break
        try:
            return {"path": path, "revision": entry.revision, "text": content.decode("utf-8")}
        except UnicodeDecodeError as exc:
            raise ValueError("This tool reads UTF-8 text files") from exc

    def write_file(self, workspace_id: str, path: str, text: str, revision: str | None = None) -> dict[str, Any]:
        """Write up to 256 KiB of UTF-8. Pass the read revision to replace a file or omit it to create one."""
        content = text.encode("utf-8")
        if len(content) > MAX_TEXT_BYTES:
            raise ValueError("Text must be at most 256 KiB")
        with self.client() as client:
            workspace = self.workspace(client, workspace_id)
            entry, digest = client.files.upload(
                workspace.root_id, workspace_path(workspace, path), content, if_revision=revision,
            )
        return {"path": path, "revision": entry.revision, "size": entry.size, "sha256": digest}

    def list_tasks(self, workspace_id: str) -> dict[str, Any]:
        """List the named tasks already configured for this workspace."""
        with self.client() as client:
            self.workspace(client, workspace_id)
            tasks = client.workspaces.tasks(workspace_id)
        return {"tasks": [{"id": task.id, "label": task.label} for task in tasks]}

    def run_task(self, workspace_id: str, task_id: str) -> dict[str, Any]:
        """Start a saved workspace task and return its job ID. Inspect it with get_job."""
        with self.client() as client:
            self.workspace(client, workspace_id)
            return asdict(client.workspaces.run_task(workspace_id, task_id))

    def git_status(self, workspace_id: str) -> dict[str, Any]:
        """Start a workspace Git status job. Inspect its result with get_job."""
        with self.client() as client:
            self.workspace(client, workspace_id)
            return asdict(client.workspaces.git(workspace_id, "status"))

    def get_job(self, job_id, wait_seconds, stdout_offset, stderr_offset):
        if not 0 <= wait_seconds <= 15:
            raise ValueError("wait_seconds must be between 0 and 15")
        with self.client() as client:
            record = client.jobs.get(job_id)
            self.scope(record.workspace_id)
            if wait_seconds and record.state not in TERMINAL:
                try:
                    record = client.jobs.wait(job_id, timeout=wait_seconds, poll_interval=1)
                except JobWaitTimeoutError:
                    record = client.jobs.get(job_id)
            result = asdict(record)
            if "job.output.read" in client.capabilities()["methods"]:
                for stream, offset, end in (
                    ("stdout", stdout_offset, record.stdout_end_offset),
                    ("stderr", stderr_offset, record.stderr_end_offset),
                ):
                    start = max(0, end - LOG_WINDOW) if offset is None else offset
                    chunk = client.jobs.read_output(job_id, stream, start, LOG_WINDOW)
                    result[stream] = {
                        "text": chunk.data.decode("utf-8", errors="replace"),
                        "offset": chunk.offset, "next_offset": chunk.next_offset, "end_offset": chunk.end_offset,
                        "gap": chunk.gap, "finished": chunk.finished,
                    }
        return result

    def cancel_job(self, job_id: str) -> dict[str, Any]:
        """Cancel a managed job from a workspace exposed by this connection."""
        with self.client() as client:
            self.scope(client.jobs.get(job_id).workspace_id)
            client.jobs.cancel(job_id)
        return {"id": job_id, "accepted": True}


def create_server(tools):
    try:
        from mcp.server.fastmcp import FastMCP
        from mcp.types import ToolAnnotations
    except ModuleNotFoundError as exc:
        if exc.name != "mcp":
            raise
        raise SystemExit("Install termux-personal with its [mcp] extra on Python 3.10 or newer") from exc

    server = FastMCP(
        "Termux Personal",
        instructions="Check status, list workspaces, then use workspace-relative file tools and named tasks. "
                     "Task tools return job IDs. Use get_job for exit status and separate stdout and stderr.",
    )
    for tool in (tools.status, tools.list_workspaces, tools.list_files, tools.read_file, tools.list_tasks):
        server.add_tool(tool, annotations=ToolAnnotations(readOnlyHint=True), structured_output=True)
    for tool in (tools.write_file, tools.run_task, tools.git_status, tools.cancel_job):
        server.add_tool(tool, structured_output=True)

    @server.tool(annotations=ToolAnnotations(readOnlyHint=True), structured_output=True)
    async def get_job(job_id: str, wait_seconds: float = 0, stdout_offset: int | None = None,
                      stderr_offset: int | None = None) -> dict[str, Any]:
        """Read a job's state, exit code and log tails. Use next_offset for incremental logs. Wait up to 15 seconds."""
        return await asyncio.to_thread(tools.get_job, job_id, wait_seconds, stdout_offset, stderr_offset)

    return server


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    connection = parser.add_mutually_exclusive_group(required=True)
    connection.add_argument("--adb", metavar="SERIAL", nargs="?", const="", help="use an authorized ADB device")
    connection.add_argument("--local", action="store_true", help="use the Unix socket inside Termux")
    parser.add_argument("--socket", help="override the Termux socket path")
    parser.add_argument("--workspace", metavar="ID", help="expose a single configured workspace")
    args = parser.parse_args()

    def connect():
        if args.local:
            default_path = os.path.join(os.path.dirname(os.path.expanduser("~")), SOCKET_NAME)
            socket_path = args.socket or os.environ.get("TERMUX_CONTROL_SOCKET") or default_path
            return TermuxClient.connect(socket_path)
        options = {"socket_path": args.socket} if args.socket else {}
        return connect_adb(args.adb or None, **options)

    tools = WorkspaceTools(connect, args.workspace, "local" if args.local else "adb")
    create_server(tools).run(transport="stdio")


if __name__ == "__main__":
    main()

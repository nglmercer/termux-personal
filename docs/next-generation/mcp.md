# Termux Personal MCP

`termux-mcp` exposes Termux Personal workspaces to any MCP client with a
local stdio server. It supports the Unix socket inside Termux and the native
bridge on a debuggable phone over authorized ADB.

## Install

Use Python 3.10 or newer. From the Termux Personal checkout:

```sh
venv_path="${XDG_DATA_HOME:-$HOME/.local/share}/termux-mcp/venv"
python3 -m venv "$venv_path"
"$venv_path/bin/python" -m pip install './sdk/python[mcp]'
server="$venv_path/bin/termux-mcp"
```

On a computer, run the [ADB setup](../../tools/termux-control/README.md) once.
Select a device by passing its serial after `--adb`. With one authorized
device, `--adb` alone also works. When the server runs inside Termux, use
`--local` for the app's Unix socket.

Register the executable as a **local stdio server**. Its command is the
absolute path in `$server` and its arguments are `["--adb", "SERIAL"]`, or
`["--local"]` inside Termux. For the three CLI clients:

```sh
codex mcp add termux -- "$server" --adb SERIAL
opencode mcp add termux --global -- "$server" --adb SERIAL
muse mcp add termux --user -- "$server" --adb SERIAL
```

Run the command for each client you use and open a new session. The client
configuration is local to your account. The server needs the Termux app's
existing Local control approval for files, jobs and workspaces.
[Codex](https://learn.chatgpt.com/docs/extend/mcp?surface=cli) ·
[OpenCode](https://opencode.ai/docs/mcp-servers/) ·
[Muse Code](https://meta-models.github.io/muse-code-sdk/next/guides/extend/mcp-servers/)

## Use with the screen off

After approving Local control, the MCP client can submit work over an
authorized ADB connection with the display off. The app keeps its foreground
service while Local control is active, including when there are no terminal
sessions. Android can still put the device to sleep. The MCP checks job state
on demand and polls once per second only when the client asks to wait.

The MCP retries a failed ADB handshake briefly before sending any tool
operation. If Android stops the Termux service, it must be started again.
To check an existing setup without opening any app window, run the setup
helper with `--headless`. [ADB setup instructions](../../tools/termux-control/README.md).

## Work on a project

Register existing Termux directories as workspaces. For example, for an
existing `$HOME/my-project` on the phone:

```sh
tools/termux-control/python/termux-adb ipc workspaces create "My project" home my-project
```

To limit the connection to one workspace, add `--workspace ID` to the
server's arguments. File paths are relative to the workspace. Existing file
updates require the revision from `read_file`. The MCP can start tasks that
are already configured in that workspace. Those tasks run with the Termux
app's UID and can access files outside their working directory.

| Tools | What they do |
| --- | --- |
| `status`, `list_workspaces` | Check the connection and find available projects. |
| `list_files`, `read_file`, `write_file` | Browse the project and edit UTF-8 files up to 256 KiB. |
| `list_tasks`, `run_task`, `git_status` | Discover saved tasks, run one, or check Git status as a job. |
| `get_job`, `cancel_job` | Get the state, exit code, and separate stdout/stderr, or cancel the job. |

The device smoke test creates its own temporary project and cleans it up:

```sh
"$venv_path/bin/python" sdk/python/tests/mcp_device_e2e.py SERIAL --server "$server"
```

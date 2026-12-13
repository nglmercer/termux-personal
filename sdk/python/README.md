# Python local control client (experimental)

The synchronous v1 client connects to an already enabled, authorized Unix socket; it does not enable local control or grant scopes. It serializes requests on a connection, negotiates version 1, and returns binary output separately from JSON metadata. `describe()` falls back to capabilities only when an older server reports that the method is missing.

```python
from termux_personal import TermuxClient, TransportError

with TermuxClient.connect("/data/data/com.termux/files/control-ipc/control.sock") as client:
    available = client.describe()
    sessions = client.sessions.list()
```

After a connection failure during a mutating request, `TransportError.outcome_unknown` is true and the connection is closed. An `RpcError` or a `ProtocolError` from an invalid mutation result can also report an unknown outcome. Do not automatically retry those requests.

Session helpers check advertised capabilities on each operation and raise `UnavailableError` when a method is absent. `sessions.write()` injects exact bytes into a PTY and does not wait for a command or provide its exit status. `sessions.read_output()` returns offsets, bytes and an explicit gap flag.

`TermuxClient.connect_adb(serial="...")` uses the native bridge through `adb shell -T` and `run-as`. It requires an authorized device, a debuggable Termux installation and active Local control. The SDK looks for `$PREFIX/bin/termux-control` and falls back to `files/termux-control-adb`. Set `bridge_path` to use a different executable. [Package and ADB setup](../../tools/termux-control/README.md).

Install the `mcp` extra on Python 3.10 or newer to expose workspace tools to
agents through a standard local MCP server. [Install and configure termux-mcp](../../docs/next-generation/mcp.md).

From the repository root, run `GSON_JAR=... bash scripts/test-control-python-sdk.sh` after compiling debug Java classes. This runs socket-pair tests and a host Java protocol interoperability test; Android socket permissions are tested separately.

`describe()` may include a `compatibility` dictionary with passive, bounded device metadata and capability states. An absent field or `UNKNOWN` means unevaluated; discovery does not run network or browser tests or grant additional permissions. A short-lived `networkObservation`, when present, reports a prior user-initiated Android test of example.com only.

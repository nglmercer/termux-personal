# Installing and repairing OpenCode and Muse Code

In Termux, open **Diagnostics → Compatibility diagnostics → OpenCode and Muse Code** for copyable commands. Run them in a normal Termux Personal session after bootstrap.

```sh
helper="$TERMUX_APP__FILES_DIR/compat-v4/termux-agent-cli"
"$helper" install opencode
"$helper" doctor opencode
"$helper" repair opencode
```

OpenCode uses the [native Termux package](https://github.com/termux/termux-packages/pull/32643) on aarch64 and x86_64. Setup uses the candidate version from the configured signed Termux APT repository. It refreshes stale indexes if necessary and checks that the installed command can report its version and help. The repair command can reinstall the recorded package version when startup fails. Use `pkg upgrade opencode` to upgrade.

The helper reports if another launcher takes precedence. `"$helper" run opencode` selects the native package explicitly without editing PATH, shell profiles, or OpenCode data. An unmanaged file at `$PREFIX/bin/opencode` must be moved aside before installation. Use the original package channel for other working installations. A Linux or npm vendor binary is not a fallback for a missing Android package.

## Muse Code

[Meta publishes Muse for Linux, macOS and Windows](https://dev.meta.ai/docs/muse-code). Check an existing vendor installation or provision its Termux runtime with these commands.

```sh
"$helper" doctor muse
"$helper" install muse
"$helper" run muse
```

For a missing or broken launcher, the optional explicit install path requires a reviewed local copy of Meta’s official shell installer and its trusted lowercase SHA-256. The hash pins the script itself. Meta’s documentation does not supply a pinned artifact for Android, and the vendor installer may fetch a changing Linux release or reject Android.

```sh
"$helper" repair muse /absolute/path/to/reviewed-meta-installer.sh TRUSTED_SHA256
```

The helper looks for `muse` on PATH and in common well-known installation directories. It checks the app’s compatibility adapters and installs the Termux PRoot, resolver and CA certificate packages when needed. The startup check exercises the PRoot Linux-root adapter before running the launcher’s help and version commands. Passing those checks does not verify sign-in, the interactive UI, or Meta’s sandbox. If the vendor installer or Linux runtime fails on your device, use a vendor-supported Linux setup and keep the Android compatibility diagnostics for the failure report.

The no-network regression tests exercise each normal `run` entry point after
setup, including a failed launch and a caller-initiated retry. The Muse
fixture runs through the shipped Muse and Linux-root adapters with a
simulated PRoot and checks its resolver, hosts and CA bindings. These fixtures
do not exercise vendor binaries, accounts, an interactive TUI, or the vendor
sandbox.

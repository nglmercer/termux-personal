# Building the Termux control package

From the Termux Personal checkout, use an Android NDK and `dpkg-deb` to
build the package from the current source. The architecture defaults to
`aarch64`. The other arguments are `arm`, `i686` and `x86_64`.

```sh
export ANDROID_NDK_HOME=/path/to/android-ndk
bash scripts/build-control-package.sh aarch64
```

The script prints the package path under `build/termux-control-package/`.
The package installs the executable at `$PREFIX/bin/termux-control`. APK
compatibility depends on the Local control protocol and methods the app
advertises. Local control and its permissions are configured in the app.

Use [the CLI and ADB setup instructions](../../../tools/termux-control/README.md)
to install it. On a debuggable ARM64 device with the required permissions
already granted, run the end-to-end smoke test from the checkout:

```sh
PYTHONPATH=sdk/python python3 sdk/python/tests/packaged_control_e2e.py
```

It creates a temporary workspace, runs a preset that exits `7`, edits the file
through the Python SDK, and reruns the preset to get exit `0`. It checks stdout
and stderr separately through the packaged CLI and removes the test workspace
and files. Pass `-s SERIAL` when several devices are connected.

The `build.sh` recipe also supports the standard Termux package builder. Copy
this directory to `packages/termux-control` in a `termux-packages` checkout
and run `./build-package.sh -a aarch64 termux-control` in its build environment.
The recipe pins a source archive with a SHA-256 checksum. For a different
checkout, follow the local sources instructions in the [Termux packages wiki](https://github.com/termux/termux-packages/wiki/Building-packages#build-local-package).

#!/usr/bin/env bash
# Build a local Termux .deb using the same build and install hooks as the recipe.
set -euo pipefail

project_dir=$(cd -- "$(dirname -- "$0")/.." && pwd)
arch=${1:-aarch64}
case "$arch" in
    aarch64) target=aarch64-linux-android ;;
    arm)     target=armv7a-linux-androideabi ;;
    i686)    target=i686-linux-android ;;
    x86_64)  target=x86_64-linux-android ;;
    *) echo "Usage: bash scripts/build-control-package.sh [aarch64|arm|i686|x86_64]" >&2; exit 2 ;;
esac
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to an Android NDK}"
command -v dpkg-deb >/dev/null || { echo "dpkg-deb is required to build the package" >&2; exit 1; }
case "$(uname -s)-$(uname -m)" in
    Linux-x86_64) host=linux-x86_64 ;;
    Darwin-x86_64|Darwin-arm64) host=darwin-x86_64 ;;
    *) echo "Use a host with an Android NDK toolchain" >&2; exit 1 ;;
esac
CC="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$host/bin/${target}21-clang"
if [[ ! -x "$CC" ]]; then
    echo "Android NDK compiler not found: $CC" >&2
    exit 1
fi
export PATH="$(dirname -- "$CC"):$PATH"
# The recipe uses the build environment's compiler command and flags.
# Put the NDK bin directory on PATH so spaces in ANDROID_NDK_HOME are supported.
CC=${CC##*/}
CFLAGS=-O2
LDFLAGS=

source "$project_dir/packaging/termux-packages/termux-control/build.sh"
out="$project_dir/build/termux-control-package"
mkdir -p "$out"
work=$(mktemp -d "$out/.stage.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
stage="$work/root"
TERMUX_PKG_SRCDIR="$project_dir"
TERMUX_PKG_BUILDDIR="$work"
TERMUX_PREFIX="$stage/data/data/com.termux/files/usr"
termux_step_make
termux_step_make_install

mkdir -p "$stage/DEBIAN"
cat > "$stage/DEBIAN/control" <<EOF
Package: termux-control
Version: ${TERMUX_PKG_VERSION}
Architecture: ${arch}
Maintainer: ${TERMUX_PKG_MAINTAINER}
Homepage: ${TERMUX_PKG_HOMEPAGE}
Description: ${TERMUX_PKG_DESCRIPTION}
EOF

package="termux-control_${TERMUX_PKG_VERSION}_${arch}.deb"
dpkg-deb --root-owner-group -Zgzip --build "$stage" "$work/$package" >&2
mv -f -- "$work/$package" "$out/$package"
printf '%s\n' "$out/$package"

TERMUX_PKG_HOMEPAGE=https://github.com/nglmercer/termux-personal
TERMUX_PKG_DESCRIPTION="Client for the opt-in Termux local control API"
TERMUX_PKG_LICENSE="GPL-3.0"
TERMUX_PKG_MAINTAINER="@nglmercer"
TERMUX_PKG_VERSION=0.1.0+git20261212
TERMUX_PKG_SRCURL=https://github.com/nglmercer/termux-personal/archive/c6779c7d2c84a0c88fbcdf3362482ea9edf3584b.tar.gz
TERMUX_PKG_SHA256=220c130f7719f43770777982477782550c1da332749b923e969e51f7cf92c3a5

termux_step_make() {
	$CC $CFLAGS -std=c11 -Wall -Wextra -Werror \
		"$TERMUX_PKG_SRCDIR/tools/termux-control/termux-control.c" \
		$LDFLAGS -o "$TERMUX_PKG_BUILDDIR/termux-control"
}

termux_step_make_install() {
	install -Dm755 "$TERMUX_PKG_BUILDDIR/termux-control" "$TERMUX_PREFIX/bin/termux-control"
}

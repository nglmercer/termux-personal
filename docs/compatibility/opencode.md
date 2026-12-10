# Updating OpenCode in Termux

If the URL installer works on your device but `opencode update` does
not, keep using the same installer URL that installed the working copy.
Installing and self-updating are different operations: the built-in
updater can select an upstream package manager or installer instead of
the Termux-compatible channel that installed the binary.

Before and after updating, check `type -a opencode opencode2` and
`opencode --version` (or `opencode2 --version` if that is the installed
command). If several copies appear, check the first path so that you
don't accidentally update a different copy. If `dpkg -S` identifies
the executable's owner, use that package's update procedure instead.
For URL-installed copies, use the same trusted URL and verify that
the same command now reports the expected version. Don't force a
different updater method or delete session data to fix a PATH conflict.

Termux does not modify your OpenCode config, intercept its update
command, or run a third-party update script for you.

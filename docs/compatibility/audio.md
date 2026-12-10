# Local audio for Termux

Audio works independently of Termux:X11, WebView, or proot. Native tools use
PulseAudio through a private Unix socket; there is no TCP listener. The
service uses Android AAudio for playback on API 26+ when available and OpenSL
ES otherwise. The microphone is a separate OpenSL ES source. Neither is
started when Termux launches.

## Start and connect

1. In a Termux shell, install the packages:
   `pkg install pulseaudio util-linux coreutils`.
2. In Termux's **Compatibility → Audio** dialog, tap **Start output**. For
   input, tap **Enable microphone** and allow Android's microphone prompt.
3. In each shell that should use this server, run:

   ```sh
   audio="$TERMUX_APP__FILES_DIR/compat-v2/termux-audio-v2"
   eval "$("$audio" env)"
   "$audio" status
   ```

   The Compatibility dialog installs the audio helper in the app's own
   directory. It does not overwrite any package, shell configuration, or
   existing helper. The CLI also supports `start`, `status`, and `stop`
   for the audio server. Microphone consent is handled in the visible app.

Leaving Termux releases the microphone but keeps output available; select
**Enable microphone** again after returning. The microphone lease also
ends if its owning app process dies. Denying microphone access does not
disable playback. This version does not provide background recording,
browser permissions, echo cancellation, or device-specific routing controls.

## Keyboard dictation and agent microphones

These modes use the microphone differently:

- **Dictate text:** Long-press the terminal and choose **Dictate text**, then
  use the mic on your Android keyboard. Check the transcript and tap
  **Insert text** to paste it into the same terminal session. This does not
  press Enter. The raw terminal keyboard is unchanged so passwords,
  shortcuts, and normal shell typing keep their existing behavior. The
  microphone icon and recognition service still depend on your keyboard's
  voice typing setting and Android permissions for that keyboard.
- **Agent microphone:** Enable the microphone in **Diagnostics → Compatibility
  → Audio**, then start a **PulseAudio-compatible** agent or recorder with
  the helper. It passes a local PulseAudio socket and microphone source only
  to that process. It cannot give a CLI a voice mode the CLI does not
  support, or route an app's direct ALSA or browser microphone access.

   ```sh
   "$TERMUX_APP__FILES_DIR/compat-v2/termux-audio-v2" run -- your-agent
   ```

Opening **Dictate text** releases Termux's agent microphone but keeps output
running. It does not turn the agent microphone back on afterwards: enable it
again deliberately if needed. Android may silence one app when two apps
try to record at once ([Android audio input policy](https://developer.android.com/media/platform/sharing-audio-input)).

## Hardware verification

Run this on an ARM64 Android phone with Termux in the foreground. An emulator
without an audio device can check the UI and unhappy paths, but does not
prove Android audio hardware support.

```sh
pactl info
pactl list short sinks           # termux_output; module-aaudio-sink or module-sles-sink
pactl list short sources         # termux_mic; do not test termux_output.monitor
paplay /path/to/known-good.wav
parecord --device=termux_mic --file-format=wav --rate=48000 --channels=1 "$TMPDIR/termux-mic-test.wav"
```

Speak briefly during recording, then press Ctrl+C. Play the WAV back and
verify it contains your voice, not just a silent file or system sound. To
verify duplex, play a known WAV while `parecord` is running (headphones
make it easier to distinguish real mic input from speaker bleed). Repeat
with permission denied, then with the app backgrounded while recording:
`termux_mic` must disappear while `termux_output` remains usable. Delete the
test WAV when done. These commands only record when you run them explicitly.

For Rust applications from [PR #25](https://github.com/nglmercer/termux-personal/pull/25),
select the PulseAudio host in CPAL and export the same `PULSE_SERVER` before
running; Rodio can use that host for playback. The standalone audio feature
does not change which backend a stock Rust crate builds for an Android target.
A GUI session should reuse this socket instead of starting a second daemon.

Run shell lifecycle tests on Linux with
`python3 -m unittest discover -s scripts/tests -p test_termux_audio.py`.

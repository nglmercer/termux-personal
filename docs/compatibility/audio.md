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
   audio="$TERMUX_APP__FILES_DIR/compat-v2/termux-audio-v3"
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

- **The keyboard's own microphone:** Enable **Settings → Termux → Terminal
  I/O → Keyboard voice typing**, then return to the terminal and use your
  keyboard's microphone as usual. This opts into Android text input instead
  of the default raw terminal input. No Termux dictation button, transcription
  service, or Termux microphone permission is required for this path. The
  keyboard must offer voice typing and have its own microphone permission.
  Termux requests no autocorrection, but not every keyboard honors it. Turn
  this setting off to restore the previous keyboard behavior.
- **The agent's own voice mode:** Enable the microphone in **Diagnostics →
  Compatibility → Audio**. Run a tool that supports PulseAudio with:

   ```sh
   "$TERMUX_APP__FILES_DIR/compat-v2/termux-audio-v3" run -- your-agent
   ```

  Use the agent's own voice control. This selects Termux's local audio devices
  for that process; it does not add voice features or replace an agent's
  direct ALSA or browser microphone backend.

The enabled agent microphone goes idle when no PulseAudio client is recording
and resumes on demand. When an agent is actively recording, stop that
recording before dictating with your keyboard: [Android can silence one of
two apps recording at once](https://developer.android.com/media/platform/sharing-audio-input).
Keyboard focus or typing does not turn the agent microphone off.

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

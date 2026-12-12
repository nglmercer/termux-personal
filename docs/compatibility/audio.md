# Local audio for Termux

Audio works independently of Termux:X11, WebView, or proot. Native tools use
PulseAudio through a private Unix socket; there is no TCP listener. The
service uses Android AAudio for playback on API 26+ when available and OpenSL
ES otherwise. Termux starts private output when it opens if PulseAudio is
installed. **Stop audio** keeps automatic output off until you start it again.
The microphone is a separate OpenSL ES source and opens through the app's
microphone control.

## Start and connect

1. In a Termux shell, install the packages:
   `pkg install pulseaudio util-linux coreutils`.
2. In Termux's **Compatibility → Audio** dialog, tap **Start output**. For
   input, tap **Enable microphone** and allow Android's microphone prompt.
3. In each shell that should use this server, run:

   ```sh
   audio="$TERMUX_APP__FILES_DIR/compat-v2/termux-audio-v5"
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

- **Muse Voice shortcut:** Hold **Alt+V** in the extra-keys bar. The preset
  sends keyboard press and release events when the terminal program requests
  them. Muse Code handles capture and transcription when its build supports
  voice. To add the preset to a custom layout, select `VOICE` in the extra-keys
  editor.
  On Muse Code 1.4.28 for Linux ARM64, the composer can show voice as ready
  and still report a build-specific microphone error when recording is requested.
  On the tested Android device, that error appeared without a new Android
  microphone access. The same release successfully transcribed a synthetic WAV
  through its file-based command.
- **The keyboard's own microphone:** Use the microphone on a compatible keyboard
  with its own microphone permission. **Settings → Termux → Terminal I/O → Keyboard
  voice typing** enables compatible keyboard dictation by default. Turn it off
  to restore raw terminal input.
- **The agent's own voice mode:** Enable the microphone in **Diagnostics →
  Compatibility → Audio**. Run a tool that supports PulseAudio with:

   ```sh
   "$TERMUX_APP__FILES_DIR/compat-v2/termux-audio-v5" run -- your-agent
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

From the host with an ADB-connected debug build, run
`python3 scripts/test-voice-device.py` to report the audio state and the
availability of the loopback tools.
After enabling the microphone in **Compatibility → Audio**, run
`python3 scripts/test-voice-device.py --loopback`. This plays a short tone via
`paplay` and checks for that frequency in the microphone stream from `parec`.
Use the phone's speaker for this test. The probe keeps mic samples in memory
on the phone and prints measurements only. It requires the Termux `python`
and `pulseaudio` packages.

The Android instrumentation test `HeldShortcutInstrumentedTest` uses a separate
pseudo-terminal to verify that the toolbar emits a press while held and a
release when lifted. It runs without a microphone, hardware keyboard, or
external CLI.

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

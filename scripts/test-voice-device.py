#!/usr/bin/env python3
"""Report Termux audio and optionally run an acoustic loopback on an ADB device."""

import argparse
import json
from pathlib import Path
import subprocess

MOBILE = Path(__file__).resolve().parents[1] / "tools/termux-control/mobile"

# Run on the device so the host only receives measurements, never microphone PCM.
LOOPBACK = r"""
from array import array
import json
import math
import os
import selectors
import subprocess
import tempfile
import time
import wave

RATE = 48000
FREQUENCY = 1375
WINDOW = RATE // 20
TONE_SECONDS = .65

def tone_power(samples, frequency):
    step = 2 * math.pi * frequency / RATE
    coefficient = 2 * math.cos(step)
    previous = before = 0.0
    for value in samples:
        previous, before = value + coefficient * previous - before, previous
    return max(0.0, previous * previous + before * before - coefficient * previous * before)

def stop(process):
    if process is None or process.poll() is not None:
        return
    process.terminate()
    try:
        process.wait(timeout=2)
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait()

def run():
    recorder = player = None
    pcm = bytearray()
    result = {"sample_rate": RATE, "test_frequency_hz": FREQUENCY}
    with tempfile.TemporaryDirectory(prefix="voice-loopback-") as directory:
        path = os.path.join(directory, "tone.wav")
        tone = array("h", (
            round(8000 * math.sin(2 * math.pi * FREQUENCY * i / RATE)
                  * min(1, i / 1000, (int(RATE * TONE_SECONDS) - i) / 1000))
            for i in range(int(RATE * TONE_SECONDS))
        ))
        with wave.open(path, "wb") as wav:
            wav.setparams((1, 2, RATE, 0, "NONE", "not compressed"))
            wav.writeframes(tone.tobytes())

        with selectors.DefaultSelector() as selector:
            try:
                recorder = subprocess.Popen(
                    ["parec", "--device=termux_mic", "--raw", "--format=s16le",
                     "--channels=1", f"--rate={RATE}", "--latency-msec=50"],
                    stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                )
                selector.register(recorder.stdout, selectors.EVENT_READ)
                start = time.monotonic()
                while time.monotonic() - start < 2.5:
                    if player is None and len(pcm) >= RATE // 2:
                        baseline_bytes = len(pcm)
                        player = subprocess.Popen(
                            ["paplay", "--device=termux_output", path],
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                        )
                    if selector.select(.05):
                        data = os.read(recorder.stdout.fileno(), 8192)
                        if not data:
                            break
                        pcm.extend(data)
                result["playback_exit"] = player.poll() if player is not None else None
            finally:
                stop(recorder)
                stop(player)

    samples = array("h")
    samples.frombytes(pcm[: len(pcm) // 2 * 2])
    result["recorded_frames"] = len(samples)
    result["peak"] = max((abs(n) for n in samples), default=0)
    result["audio_input"] = "pass" if len(samples) >= RATE and result["peak"] else "fail"
    result["audio_output"] = "pass" if result["playback_exit"] == 0 else "fail"
    result["acoustic_loopback"] = "not_detected"
    if player is not None:
        baseline = samples[: baseline_bytes // 2]
        signal = samples[baseline_bytes // 2 :]
        baseline_power = max((
            tone_power(baseline[i:i + WINDOW], FREQUENCY)
            for i in range(0, len(baseline) - WINDOW + 1, WINDOW)
        ), default=0.0)
        detected = 0
        for i in range(0, len(signal) - WINDOW + 1, WINDOW):
            segment = signal[i:i + WINDOW]
            power = tone_power(segment, FREQUENCY)
            neighboring = max(tone_power(segment, FREQUENCY - 100), tone_power(segment, FREQUENCY + 100))
            # Require the same frequency in multiple windows, above ambient and adjacent bands.
            if power > 16 * max(baseline_power, neighboring, 1) and power > (8 * WINDOW) ** 2:
                detected += 1
        result["tone_windows"] = detected
        if detected >= 3:
            result["acoustic_loopback"] = "pass"
    return result

print(json.dumps(run()))
"""

DEVICE_STATUS = r"""
runner="${HOME%/*}/compat-v2/termux-audio-v5"
if [ ! -x "$runner" ]; then
    printf '%s\n' 'error=Install the Termux build with the v5 audio helper.'
    exit 1
fi
"$runner" status || exit "$?"
for program in python3 parec paplay; do
    if command -v "$program" >/dev/null 2>&1; then
        printf '%s=available\n' "$program"
    else
        printf '%s=missing\n' "$program"
    fi
done
"""


def mobile(serial, command, script=None):
    args = [str(MOBILE)]
    if serial:
        args += ["-s", serial]
    args.append(command)
    if script:
        args.append(script)
    return subprocess.run(args, text=True, capture_output=True, check=False, timeout=35)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("-s", "--serial", help="ADB device serial")
    parser.add_argument("--loopback", action="store_true",
                        help="Play a short tone and measure the already enabled Termux mic locally")
    args = parser.parse_args()

    report = {}
    success = True
    try:
        info = mobile(args.serial, "info")
        if info.returncode:
            raise RuntimeError(info.stderr.strip() or info.stdout.strip())
        report["device"] = json.loads(info.stdout)
        status = mobile(args.serial, "exec", DEVICE_STATUS)
        report["termux"] = dict(line.split("=", 1) for line in status.stdout.splitlines() if "=" in line)
        if status.returncode:
            raise RuntimeError(status.stderr.strip() or report["termux"].get("error", "Audio status failed"))
        if args.loopback:
            state = report["termux"]
            if state.get("output") != "on" or state.get("microphone") != "on":
                raise RuntimeError("Enable the microphone in Termux's Compatibility → Audio dialog first.")
            if any(state.get(name) != "available" for name in ("python3", "parec", "paplay")):
                raise RuntimeError("Loopback requires the Termux python and pulseaudio packages.")
            run = '"${HOME%/*}/compat-v2/termux-audio-v5" run -- python3 - <<\'TERMUX_LOOPBACK\'\n'
            result = mobile(args.serial, "exec", run + LOOPBACK + "\nTERMUX_LOOPBACK")
            if result.returncode:
                raise RuntimeError(result.stderr.strip() or result.stdout.strip() or "Loopback command failed")
            report["loopback"] = json.loads(result.stdout)
            success = all(report["loopback"][field] == "pass"
                          for field in ("audio_input", "audio_output", "acoustic_loopback"))
    except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired) as error:
        report["error"] = str(error)
        success = False
    print(json.dumps(report, indent=2, ensure_ascii=False))
    return 0 if success else 1


if __name__ == "__main__":
    raise SystemExit(main())

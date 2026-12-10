package com.termux.app.compat.audio;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.widget.Toast;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.termux.R;
import com.termux.app.compat.cli.WebCommandShim;
import com.termux.shared.logger.Logger;
import com.termux.shared.termux.TermuxConstants;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Starts a private PulseAudio instance explicitly and releases its mic source when Termux hides. */
public final class TermuxAudio {
    public static final int REQUEST_MICROPHONE = 14721;
    private static final int MAX_OUTPUT = 4096;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private final Activity activity;
    private final Context application;
    private volatile boolean visible;
    // Accessed only on WORKER. stdin owns the microphone lease.
    private Process microphone;

    public TermuxAudio(Activity activity) {
        this.activity = activity;
        this.application = activity.getApplicationContext();
    }

    public void onStart() { visible = true; }

    public void onStop() {
        visible = false;
        WORKER.execute(() -> {
            try { releaseMicrophone(); }
            catch (IOException e) { Logger.logWarn("TermuxAudio", "Could not release the microphone session"); }
        });
    }

    public void show() {
        perform("status");
    }

    /** Give the keyboard exclusive access before opening the text editor. Do not restart capture automatically. */
    public void prepareForDictation(Runnable ready) {
        WORKER.execute(() -> {
            if (!visible) return;
            boolean released = true;
            try {
                releaseMicrophone();
            } catch (IOException e) {
                released = false;
            }
            // The helper can still confirm that no microphone is active
            // even if its old lease did not shut down cleanly.
            if (helper(application).canExecute()) {
                try {
                    run(application, "mic-off");
                    released = true;
                } catch (IOException e) {
                    released = false;
                }
            }
            boolean canDictate = released;
            activity.runOnUiThread(() -> {
                if (!visible || activity.isFinishing() || activity.isDestroyed()) return;
                if (canDictate) ready.run();
                else Toast.makeText(activity, R.string.terminal_dictation_mic_busy, Toast.LENGTH_LONG).show();
            });
        });
    }

    public void onMicrophonePermissionResult(boolean granted) {
        if (granted) {
            if (visible) perform("mic-on");
        } else if (visible) {
            Toast.makeText(activity, R.string.compat_audio_permission_denied, Toast.LENGTH_LONG).show();
            show();
        }
    }

    private void requestMicrophone() {
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED) {
            perform("mic-on");
        } else {
            ActivityCompat.requestPermissions(activity, new String[]{ Manifest.permission.RECORD_AUDIO },
                REQUEST_MICROPHONE);
        }
    }

    private void perform(String command) {
        WORKER.execute(() -> {
            if (!visible) return;
            if (WebCommandShim.ensureAudio(application) != WebCommandShim.Status.READY) {
                present(null, activity.getString(R.string.compat_audio_helper_unavailable));
                return;
            }
            String error = null;
            try {
                switch (command) {
                    case "mic-on":
                        openMicrophone();
                        break;
                    case "mic-off":
                    case "stop":
                        releaseMicrophone();
                        run(application, command);
                        break;
                    case "start":
                        run(application, command);
                        break;
                    default:
                        break;
                }
            } catch (IOException e) {
                error = e.getMessage();
            }
            try {
                present(run(application, "status"), error);
            } catch (IOException e) {
                present(null, error == null ? e.getMessage() : error);
            }
        });
    }

    private void present(String status, String error) {
        activity.runOnUiThread(() -> {
            if (!visible || activity.isFinishing() || activity.isDestroyed()) return;
            boolean output = status != null && status.startsWith("output=on\n");
            boolean mic = status != null && status.endsWith("microphone=on");
            String state = activity.getString(R.string.compat_audio_status,
                activity.getString(output ? R.string.compat_audio_on :
                    status == null || status.startsWith("output=unavailable") ? R.string.compat_audio_unavailable : R.string.compat_audio_off),
                activity.getString(mic ? R.string.compat_audio_on : R.string.compat_audio_off));
            String command = "\"$TERMUX_APP__FILES_DIR/compat-v2/termux-audio-v2\"";
            AlertDialog.Builder dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.compat_audio_title)
                .setMessage(state + "\n\n" + activity.getString(R.string.compat_audio_description, command)
                    + (error == null ? "" : "\n\n" + error))
                .setNegativeButton(android.R.string.cancel, null);
            if (status != null) {
                dialog.setPositiveButton(output ? R.string.compat_audio_stop : R.string.compat_audio_start,
                    (d, which) -> perform(output ? "stop" : "start"))
                    .setNeutralButton(mic ? R.string.compat_audio_mic_off : R.string.compat_audio_mic_on,
                        (d, which) -> { if (mic) perform("mic-off"); else requestMicrophone(); });
            }
            dialog.show();
        });
    }

    private static File helper(Context context) {
        return new File(context.getFilesDir(), "compat-v2/termux-audio-v2");
    }

    private void openMicrophone() throws IOException {
        if (!visible ||
            ContextCompat.checkSelfPermission(application, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;
        // If the private daemon was stopped from the CLI, the waiting
        // lease process may still exist. Clear it before opening a new one.
        releaseMicrophone();
        if (!visible) return;
        Process process = launch(application, "mic-session");
        boolean opened = false;
        try {
            // The helper announces the lease after confirming the actual hardware
            // source and holds stdin open until the activity closes it.
            BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
            String error = null;
            for (String line; (line = reader.readLine()) != null; ) {
                if ("microphone=on".equals(line)) {
                    microphone = process;
                    opened = true;
                    break;
                }
                if (line.startsWith("termux-audio:")) error = line;
            }
            if (!opened) throw new IOException(error == null ? application.getString(R.string.compat_audio_unavailable) : error);
            if (!visible) releaseMicrophone();
        } finally {
            if (!opened) {
                try { process.getOutputStream().close(); } finally { process.destroy(); }
            }
        }
    }

    private void releaseMicrophone() throws IOException {
        Process process = microphone;
        microphone = null;
        if (process == null) return;
        try {
            process.getOutputStream().close();
            if (process.waitFor() != 0) throw new IOException(application.getString(R.string.compat_audio_unavailable));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(application.getString(R.string.compat_audio_unavailable), e);
        } finally {
            process.destroy();
        }
    }

    private static Process launch(Context context, String command) throws IOException {
        final String prefix = TermuxConstants.TERMUX_PREFIX_DIR_PATH;
        final File file = helper(context);
        ProcessBuilder builder = new ProcessBuilder("/system/bin/sh", file.getPath(), command)
            .directory(context.getFilesDir()).redirectErrorStream(true);
        Map<String, String> env = builder.environment();
        env.put("PREFIX", prefix);
        env.put("TERMUX_APP__FILES_DIR", context.getFilesDir().getAbsolutePath());
        env.put("PATH", prefix + "/bin:/system/bin");
        env.put("HOME", TermuxConstants.TERMUX_HOME_DIR_PATH);
        env.put("TMPDIR", TermuxConstants.TERMUX_TMP_PREFIX_DIR_PATH);
        return builder.start();
    }

    private static String run(Context context, String command) throws IOException {
        Process process = launch(context, command);
        try (InputStream input = process.getInputStream()) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] bytes = new byte[512];
            for (int read; (read = input.read(bytes)) != -1; ) {
                int keep = Math.min(MAX_OUTPUT - output.size(), read);
                if (keep > 0) output.write(bytes, 0, keep);
            }
            String response = new String(output.toByteArray(), StandardCharsets.UTF_8).trim();
            if (process.waitFor() == 0) return response;
            throw new IOException(response.isEmpty() ? context.getString(R.string.compat_audio_unavailable) : response);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(context.getString(R.string.compat_audio_unavailable), e);
        } finally {
            process.destroy();
        }
    }
}

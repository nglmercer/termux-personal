package com.termux.app.terminal.clipboard;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.SystemClock;
import android.view.KeyEvent;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.termux.app.TermuxActivity;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class NativeClipboardInstrumentedTest {
    @Test public void runningTerminalCopiesThroughOsc52AndPastesWithAndroidKey() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String fixture = "native-clipboard-" + UUID.randomUUID();
        File ready = new File(context.getCacheDir(), fixture + "-ready");
        File result = new File(context.getCacheDir(), fixture + "-result");
        ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        try (ActivityScenario<TermuxActivity> scenario = ActivityScenario.launch(TermuxActivity.class)) {
            assertTrue("Termux has a focused bootstrapped terminal", until(() -> check(scenario, () ->
                new File(context.getFilesDir(), "compat-v4/termux-clipboard-copy").canExecute())));
            scenario.onActivity(activity -> activity.getCurrentSession().write(
                "printf '%s' " + fixture + " | \"$TERMUX_APP__FILES_DIR/compat-v4/termux-clipboard-copy\"\n"));
            assertTrue("The native Android clipboard receives the terminal output", until(() -> check(scenario, () -> {
                ClipData data = clipboard.getPrimaryClip();
                return data != null && data.getItemCount() > 0 && fixture.equals(String.valueOf(data.getItemAt(0).getText()));
            })));

            scenario.onActivity(activity -> activity.getCurrentSession().write(
                "printf '\\033[?2004l'; touch '" + ready + "'; IFS= read -r line; printf '%s' \"$line\" > '" + result + "'\n"));
            assertTrue("The shell is about to read the pasted input", until(ready::isFile));
            scenario.onActivity(activity -> {
                clipboard.setPrimaryClip(ClipData.newPlainText("test fixture", fixture));
                activity.getTerminalView().onKeyDown(KeyEvent.KEYCODE_PASTE,
                    new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PASTE));
                activity.getCurrentSession().write("\n");
            });
            byte[] expected = fixture.getBytes(StandardCharsets.UTF_8);
            assertTrue("The pasted bytes reached the shell", until(() -> result.length() == expected.length));
            byte[] actual = new byte[expected.length];
            try (FileInputStream input = new FileInputStream(result)) {
                assertEquals(expected.length, input.read(actual));
            }
            assertEquals(fixture, new String(actual, StandardCharsets.UTF_8));
        } finally {
            ready.delete();
            result.delete();
        }
    }

    private static boolean check(ActivityScenario<TermuxActivity> scenario, BooleanSupplier condition) {
        AtomicBoolean result = new AtomicBoolean();
        scenario.onActivity(activity -> result.set(activity.hasWindowFocus() && activity.getCurrentSession() != null &&
            activity.getCurrentSession().getEmulator() != null && condition.getAsBoolean()));
        return result.get();
    }

    private static boolean until(BooleanSupplier condition) {
        long deadline = SystemClock.elapsedRealtime() + 45_000;
        do {
            if (condition.getAsBoolean()) return true;
            SystemClock.sleep(200);
        } while (SystemClock.elapsedRealtime() < deadline);
        return false;
    }
}

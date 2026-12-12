package com.termux.app.terminal.io;

import android.app.Instrumentation;
import android.content.Context;
import android.os.SystemClock;
import android.view.ContextThemeWrapper;
import android.view.MotionEvent;
import android.view.View;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.termux.R;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.shared.termux.terminal.io.TerminalExtraKeys;
import com.termux.terminal.TerminalSession;
import com.termux.view.TerminalView;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;

@RunWith(AndroidJUnit4.class)
public class HeldShortcutInstrumentedTest {
    private static final String PRESS = "\033[118;3:1u";
    private static final String RELEASE = "\033[118;3:3u";

    @Test(timeout = 20000) public void voicePresetWritesPressImmediatelyAndReleaseOnLift() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context context = instrumentation.getTargetContext();
        File fixture = new File(context.getCacheDir(), "held-key-" + UUID.randomUUID());
        AtomicReference<TerminalSession> session = new AtomicReference<>();
        AtomicReference<View> key = new AtomicReference<>();
        // The child negotiates key events and records only this fixture's PTY input.
        String script = "stty raw -echo || exit 1; printf '\\033[>3u'; "
            + "dd bs=1 count=20 of=\"$1\" 2>/dev/null";
        ExtraKeysInfo layout = new ExtraKeysInfo("[[{key:'VOICE',display:'Alt+V'}]]", "default",
            ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        try {
            instrumentation.runOnMainSync(() -> {
                Context themed = new ContextThemeWrapper(context, R.style.Theme_TermuxApp_DayNight_NoActionBar);
                TerminalView terminal = new TerminalView(themed, null);
                terminal.setTerminalViewClient(new TermuxTerminalViewClientBase());
                terminal.setTextSize(16);
                terminal.layout(0, 0, 640, 480);
                TerminalSession child = new TerminalSession("/system/bin/sh", context.getCacheDir().getPath(),
                    new String[]{"sh", "-c", script, "held-key", fixture.getPath()},
                    new String[]{"PATH=/system/bin", "TERM=xterm-256color"}, null, new TermuxTerminalSessionClientBase());
                session.set(child);
                terminal.attachSession(child);

                ExtraKeysView toolbar = new ExtraKeysView(themed, null);
                toolbar.setExtraKeysViewClient(new TerminalExtraKeys(terminal));
                toolbar.reload(layout, 64);
                toolbar.measure(View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(64, View.MeasureSpec.EXACTLY));
                toolbar.layout(0, 0, 160, 64);
                key.set(toolbar.getChildAt(0));
            });
            awaitBytes(fixture, 0);
            AtomicBoolean negotiated = new AtomicBoolean();
            long deadline = SystemClock.uptimeMillis() + 4000;
            do {
                instrumentation.runOnMainSync(() ->
                    negotiated.set(session.get().getEmulator().isKeyEventReportingRequested()));
                if (!negotiated.get()) SystemClock.sleep(25);
            } while (!negotiated.get() && SystemClock.uptimeMillis() < deadline);
            org.junit.Assert.assertTrue("Fixture did not request key events", negotiated.get());
            long downTime = SystemClock.uptimeMillis();
            touch(instrumentation, key.get(), downTime, MotionEvent.ACTION_DOWN);
            assertEquals(PRESS, awaitBytes(fixture, PRESS.length()));
            touch(instrumentation, key.get(), downTime, MotionEvent.ACTION_UP);
            assertEquals(PRESS + RELEASE, awaitBytes(fixture, PRESS.length() + RELEASE.length()));
        } finally {
            instrumentation.runOnMainSync(() -> {
                TerminalSession child = session.get();
                if (child != null) child.finishIfRunning();
            });
            fixture.delete();
        }
    }

    private static void touch(Instrumentation instrumentation, View key, long downTime, int action) {
        instrumentation.runOnMainSync(() -> {
            MotionEvent event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 8, 8, 0);
            try {
                key.dispatchTouchEvent(event);
            } finally {
                event.recycle();
            }
        });
    }

    private static String awaitBytes(File fixture, int count) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 4000;
        while ((!fixture.exists() || fixture.length() < count) && SystemClock.uptimeMillis() < deadline)
            SystemClock.sleep(25);
        try (FileInputStream input = new FileInputStream(fixture); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[32];
            for (int read; (read = input.read(buffer)) != -1; ) output.write(buffer, 0, read);
            return new String(output.toByteArray(), StandardCharsets.US_ASCII);
        }
    }
}

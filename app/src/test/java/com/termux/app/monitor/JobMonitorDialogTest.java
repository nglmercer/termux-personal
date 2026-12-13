package com.termux.app.monitor;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.termux.R;
import com.termux.app.control.jobs.AppShellJobAdapter;
import com.termux.app.control.jobs.JobAuthority;
import com.termux.app.control.jobs.JobCoordinator;
import com.termux.app.control.jobs.JobIoPool;
import com.termux.app.control.jobs.JobOutputStore;
import com.termux.app.control.jobs.JobRecord;
import com.termux.app.control.jobs.JobRegistry;
import com.termux.app.control.jobs.JobSpec;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class JobMonitorDialogTest {
    @Test public void displaysNewOutputAndClosingDoesNotStopTheJob() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        JobRegistry registry = new JobRegistry(new JobIoPool(2), new JobOutputStore(), 2);
        JobCoordinator jobs = new JobCoordinator(registry, new AppShellJobAdapter(activity), (job, epoch) -> null, new JobAuthority());
        JobSpec spec = new JobSpec("echo", Collections.emptyList(), null, null, Collections.emptyMap(), null,
            0, JobSpec.Presentation.BACKGROUND, null);
        JobRegistry.Entry entry = registry.admit(spec, 1, 500).entry;
        JobRecord record = entry.record();
        String id = record.snapshot().id;
        record.begin();
        record.started(123, 1);

        AtomicInteger saves = new AtomicInteger();
        AlertDialog monitor = JobMonitorDialog.show(activity, jobs, id, () -> {}, saves::incrementAndGet);
        try {
            assertNotNull(findText(monitor.getWindow().getDecorView(), activity.getString(R.string.jobs_live_waiting)));
            append(entry, JobOutputStore.Stream.STDOUT, "first line\n");
            tick();
            assertNotNull(findText(monitor.getWindow().getDecorView(), "first line\n"));

            append(entry, JobOutputStore.Stream.STDERR, "warning\n");
            findText(monitor.getWindow().getDecorView(), activity.getString(R.string.jobs_detail_stderr)).performClick();
            assertNotNull(findText(monitor.getWindow().getDecorView(), "warning\n"));
            monitor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertEquals(1, saves.get());
            assertNotNull(findText(monitor.getWindow().getDecorView(), "warning\n"));
            monitor.dismiss();
            tick();
            assertFalse(monitor.isShowing());
            assertEquals(JobRecord.State.RUNNING, record.snapshot().state);

            append(entry, JobOutputStore.Stream.STDOUT, "final line\n");
            entry.output().finish();
            record.complete(JobRecord.State.EXITED, 7, null, 2);
            monitor = JobMonitorDialog.show(activity, jobs, id, () -> {}, saves::incrementAndGet);
            assertNotNull(findText(monitor.getWindow().getDecorView(), "first line\nfinal line\n"));
            String state = activity.getString(R.string.jobs_state_exit, "exited", 7);
            assertNotNull(findText(monitor.getWindow().getDecorView(), activity.getString(R.string.jobs_detail_state, state)));
        } finally {
            monitor.dismiss();
            jobs.stopAccepting();
            jobs.closeIfIdle();
            activity.finish();
        }
    }

    private static void append(JobRegistry.Entry entry, JobOutputStore.Stream stream, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        entry.output().append(stream, bytes, 0, bytes.length);
    }

    private static void tick() {
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
    }

    private static TextView findText(View view, String label) {
        if (view instanceof TextView && label.contentEquals(((TextView) view).getText())) return (TextView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findText(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }
}

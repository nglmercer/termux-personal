package com.termux.app.control.jobs;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class JobLogStoreTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void checkpointsRunningJobAndSavesTheFinalResultEvenAfterRegistryEviction() throws Exception {
        File directory = temp.newFolder();
        JobLogStore store = new JobLogStore(directory);
        try (JobRegistry registry = new JobRegistry(new JobIoPool(2), new JobOutputStore(), 1)) {
            JobSpec spec = new JobSpec("echo", Collections.emptyList(), null, null, Collections.emptyMap(), null,
                0, JobSpec.Presentation.BACKGROUND, null);
            JobRegistry.Entry entry = registry.admit(spec, 1, 500).entry;
            JobRecord job = entry.record();
            String id = job.snapshot().id;
            job.begin();
            job.started(123, 1000);
            append(entry.output(), JobOutputStore.Stream.STDOUT, "before\n");

            save(store, registry.openLogCapture(id));
            JobLogStore.Record partial = new JobLogStore(directory).read(id);
            assertFalse(partial.finished());
            assertEquals("before\n", text(partial.stdout));

            append(entry.output(), JobOutputStore.Stream.STDOUT, "after\n");
            append(entry.output(), JobOutputStore.Stream.STDERR, "warning\n");
            entry.output().finish();
            entry.capture().discardIfUnstarted();
            job.complete(JobRecord.State.EXITED, 7, null, 3900);
            assertEquals(JobRegistry.Status.ACCEPTED, registry.admit(spec, 1, 500).status);

            JobLogStore.Record finished = store.read(id);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (!finished.finished() && System.nanoTime() < deadline) {
                Thread.sleep(25);
                finished = store.read(id);
            }
            finished = new JobLogStore(directory).read(id);
            assertTrue(finished.finished());
            assertTrue(finished.outputComplete);
            assertEquals("before\nafter\n", text(finished.stdout));
            assertEquals("warning\n", text(finished.stderr));
            assertEquals(Integer.valueOf(7), finished.exitCode);
            assertEquals(1000, finished.startedAt);
            assertEquals(3900, finished.endedAt);
            assertEquals(2900, finished.durationMillis());
        }
    }

    @Test public void boundsSavedStreamsAndRemovesOldestLogs() throws Exception {
        File directory = temp.newFolder();
        JobLogStore store = new JobLogStore(directory);
        try (JobOutputStore outputs = new JobOutputStore()) {
            for (int i = 0; i <= JobLogStore.MAX_RECORDS; i++) {
                String id = String.format(java.util.Locale.ROOT, "job_%032x", i);
                JobOutputStore.Output output = outputs.reserve(id);
                byte[] oversized = new byte[JobLogStore.STREAM_BYTES + 17];
                output.append(JobOutputStore.Stream.STDOUT, oversized, 0, oversized.length);
                output.finish();
                JobRecord job = new JobRecord(id, null, 1);
                job.complete(JobRecord.State.EXITED, 0, null, 1);
                save(store, new JobLogStore.Capture(job, output));
                assertTrue(new File(directory, id + ".log").setLastModified(1000L * (i + 1)));
                JobLogStore.Record saved = store.read(id);
                assertEquals(17, saved.stdout.offset);
                assertEquals(JobLogStore.STREAM_BYTES, saved.stdout.data.length);
                assertEquals(0, saved.stderr.data.length);
                outputs.remove(id);
            }
        }
        assertEquals(JobLogStore.MAX_RECORDS, store.list().length);
        assertFalse(new File(directory, "job_00000000000000000000000000000000.log").exists());
    }

    private static void save(JobLogStore store, JobLogStore.Capture capture) throws Exception {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        store.save(capture, result::complete);
        assertTrue(result.get(5, TimeUnit.SECONDS));
    }

    private static void append(JobOutputStore.Output output, JobOutputStore.Stream stream, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        output.append(stream, bytes, 0, bytes.length);
    }

    private static String text(JobLogStore.StreamLog stream) {
        return new String(stream.data, StandardCharsets.UTF_8);
    }
}

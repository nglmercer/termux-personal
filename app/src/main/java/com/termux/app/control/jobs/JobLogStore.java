package com.termux.app.control.jobs;

import com.termux.terminal.OutputReplayBuffer;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** App-private, opt-in job logs. Only the UI can request a save. */
public final class JobLogStore {
    static final int STREAM_BYTES = OutputReplayBuffer.MAX_READ;
    static final int MAX_RECORDS = 32;
    private static final int FORMAT_VERSION = 1;
    private static final long CHECKPOINT_SECONDS = 2;
    private static final Pattern ID = Pattern.compile("job_[0-9a-f]{32}");
    private static final Pattern FILE_NAME = Pattern.compile(ID.pattern() + "\\.log");
    private static final Comparator<File> NEWEST_FIRST = (a, b) -> {
        int byTime = Long.compare(b.lastModified(), a.lastModified());
        return byTime != 0 ? byTime : b.getName().compareTo(a.getName());
    };

    private final File mDirectory;
    private final Set<String> mSaving = new HashSet<>();
    private final ScheduledThreadPoolExecutor mWriter = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "TermuxJobLog");
        thread.setDaemon(true);
        return thread;
    });

    public JobLogStore(File directory) {
        mDirectory = directory;
        mWriter.setKeepAliveTime(15, TimeUnit.SECONDS);
        mWriter.allowCoreThreadTimeOut(true);
    }

    public interface SaveCallback { void finished(boolean success); }

    /** Starts a save without tying it to the monitor or activity lifetime. */
    public void save(Capture capture, SaveCallback callback) {
        synchronized (mSaving) {
            if (mSaving.contains(capture.jobId)) return;
            if (mSaving.size() < MAX_RECORDS) {
                mSaving.add(capture.jobId);
                mWriter.execute(new Save(capture, callback));
                return;
            }
        }
        callback.finished(false);
    }

    private final class Save implements Runnable {
        private final Capture mCapture;
        private final SaveCallback mCallback;
        private Record mPrevious;

        Save(Capture capture, SaveCallback callback) {
            mCapture = capture;
            mCallback = callback;
        }

        @Override public void run() {
            boolean first = mPrevious == null;
            try {
                Record next = mCapture.snapshot(mPrevious);
                if (next != mPrevious) write(next);
                mPrevious = next;
                if (!next.finished() && !mCapture.isDetached(next)) {
                    mWriter.schedule(this, CHECKPOINT_SECONDS, TimeUnit.SECONDS);
                } else {
                    forget(mCapture.jobId);
                }
            } catch (IOException e) {
                forget(mCapture.jobId);
                mCallback.finished(false);
                return;
            }
            if (first) mCallback.finished(true);
        }
    }

    private void forget(String jobId) {
        synchronized (mSaving) { mSaving.remove(jobId); }
    }

    /** Newest save first. Does not read any output bytes. */
    public synchronized File[] list() {
        File[] files = mDirectory.listFiles((dir, name) -> FILE_NAME.matcher(name).matches());
        if (files == null) return new File[0];
        Arrays.sort(files, NEWEST_FIRST);
        return files;
    }

    public synchronized Record read(String jobId) throws IOException {
        File file = fileFor(jobId);
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            if (in.readInt() != FORMAT_VERSION) throw new IOException("Unknown job log format");
            JobRecord.State state = readState(in);
            long savedAt = in.readLong();
            long startedAt = in.readLong();
            long endedAt = in.readLong();
            Integer exitCode = in.readBoolean() ? in.readInt() : null;
            boolean outputFinished = in.readBoolean();
            boolean outputComplete = in.readBoolean();
            StreamLog stdout = readStream(in);
            StreamLog stderr = readStream(in);
            if (in.read() != -1) throw new IOException("Unexpected data in saved job log");
            return new Record(jobId, state, savedAt, startedAt, endedAt, exitCode, outputFinished, outputComplete, stdout, stderr);
        }
    }

    private static JobRecord.State readState(DataInputStream in) throws IOException {
        try { return JobRecord.State.valueOf(in.readUTF()); }
        catch (IllegalArgumentException e) { throw new IOException("Invalid saved job state", e); }
    }

    private static StreamLog readStream(DataInputStream in) throws IOException {
        long offset = in.readLong();
        int length = in.readInt();
        if (offset < 0 || length < 0 || length > STREAM_BYTES || offset > Long.MAX_VALUE - length)
            throw new IOException("Invalid size in saved job log");
        byte[] data = new byte[length];
        in.readFully(data);
        return new StreamLog(offset, data);
    }

    private synchronized void write(Record record) throws IOException {
        if (!mDirectory.isDirectory() && !mDirectory.mkdirs()) throw new IOException("Cannot open job log directory");
        File file = fileFor(record.jobId);
        File pending = new File(mDirectory, ".pending");
        try {
            try (FileOutputStream raw = new FileOutputStream(pending);
                 DataOutputStream out = new DataOutputStream(new BufferedOutputStream(raw))) {
                out.writeInt(FORMAT_VERSION);
                out.writeUTF(record.state.name());
                out.writeLong(record.savedAt);
                out.writeLong(record.startedAt);
                out.writeLong(record.endedAt);
                out.writeBoolean(record.exitCode != null);
                if (record.exitCode != null) out.writeInt(record.exitCode);
                out.writeBoolean(record.outputFinished);
                out.writeBoolean(record.outputComplete);
                writeStream(out, record.stdout);
                writeStream(out, record.stderr);
                out.flush();
                raw.getFD().sync();
            }
            if (!file.exists()) makeRoom();
            if (!pending.renameTo(file)) throw new IOException("Cannot publish saved job log");
        } finally {
            pending.delete();
        }
    }

    /** All files have a maximum of two 64 KiB tails plus fixed metadata. */
    private void makeRoom() throws IOException {
        File[] files = list();
        int count = files.length;
        for (int i = files.length - 1; i >= 0 && count >= MAX_RECORDS; i--) {
            String name = files[i].getName();
            synchronized (mSaving) {
                if (mSaving.contains(name.substring(0, name.length() - 4))) continue;
            }
            if (!files[i].delete()) throw new IOException("Cannot remove old saved job log");
            count--;
        }
        if (count >= MAX_RECORDS) throw new IOException("Saved job log limit reached");
    }

    private File fileFor(String jobId) throws IOException {
        if (!ID.matcher(jobId).matches()) throw new IOException("Invalid job ID");
        return new File(mDirectory, jobId + ".log");
    }

    private static void writeStream(DataOutputStream out, StreamLog stream) throws IOException {
        out.writeLong(stream.offset);
        out.writeInt(stream.data.length);
        out.write(stream.data);
    }

    public static final class Record {
        public final String jobId;
        public final JobRecord.State state;
        /** Wall-clock milliseconds. A negative start/end means the event has not been observed. */
        public final long savedAt, startedAt, endedAt;
        public final Integer exitCode;
        public final boolean outputFinished, outputComplete;
        public final StreamLog stdout, stderr;

        private Record(String jobId, JobRecord.State state, long savedAt, long startedAt, long endedAt, Integer exitCode,
                       boolean outputFinished, boolean outputComplete, StreamLog stdout, StreamLog stderr) {
            this.jobId = jobId;
            this.state = state;
            this.savedAt = savedAt;
            this.startedAt = startedAt;
            this.endedAt = endedAt;
            this.exitCode = exitCode;
            this.outputFinished = outputFinished;
            this.outputComplete = outputComplete;
            this.stdout = stdout;
            this.stderr = stderr;
        }

        public boolean finished() { return JobRecord.isTerminal(state) && outputFinished; }

        public long durationMillis() {
            return startedAt < 0 ? -1 : Math.max(0, (endedAt < 0 ? savedAt : endedAt) - startedAt);
        }
    }

    public static final class StreamLog {
        public final long offset;
        public final byte[] data;
        private StreamLog(long offset, byte[] data) { this.offset = offset; this.data = data; }
        private long endOffset() { return offset + data.length; }
    }

    /** An opt-in reader that keeps the last snapshot readable if the registry removes the job. */
    public static final class Capture {
        private final String jobId;
        private JobRecord mJob;
        private JobOutputStore.Output mOutput;
        private Record mDetached;

        Capture(JobRecord job, JobOutputStore.Output output) {
            jobId = job.snapshot().id;
            mJob = job;
            mOutput = output;
        }

        /** The registry calls this before closing either stream. No disk I/O. */
        synchronized void detach() {
            mDetached = snapshot(null);
            mJob = null;
            mOutput = null;
        }

        synchronized Record snapshot(Record previous) {
            if (mDetached != null) return mDetached;
            JobRecord.Snapshot job = mJob.snapshot();
            synchronized (mOutput) {
                JobOutputStore.Offsets offsets = mOutput.offsets();
                if (previous != null && previous.state == job.state && previous.startedAt == time(job.startedAt) &&
                    previous.endedAt == time(job.endedAt) && previous.outputFinished == mOutput.isFinished() &&
                    previous.stdout.endOffset() == offsets.stdoutEndOffset && previous.stderr.endOffset() == offsets.stderrEndOffset)
                    return previous;
                JobOutputStore.Read stdout = tail(JobOutputStore.Stream.STDOUT, offsets.stdoutEndOffset);
                JobOutputStore.Read stderr = tail(JobOutputStore.Stream.STDERR, offsets.stderrEndOffset);
                return new Record(jobId, job.state, System.currentTimeMillis(), time(job.startedAt), time(job.endedAt),
                    job.exitCode, stdout.finished, stdout.complete, new StreamLog(stdout.data.offset, stdout.data.data),
                    new StreamLog(stderr.data.offset, stderr.data.data));
            }
        }

        synchronized boolean isDetached(Record record) { return mDetached == record; }

        private JobOutputStore.Read tail(JobOutputStore.Stream stream, long end) {
            return mOutput.readSnapshot(stream, Math.max(0, end - STREAM_BYTES), STREAM_BYTES);
        }

        private static long time(Long time) { return time == null ? -1 : time; }
    }
}

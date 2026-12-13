package com.termux.app.control.jobs;

import java.util.HashMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import com.termux.terminal.OutputReplayBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Internal admission and worker orchestration; not an authorization or IPC entry point. */
public final class JobCoordinator {
    public enum StartStatus { ACCEPTED, REPLAY, CONFLICT, DENIED, LIMIT_REACHED, UNSUPPORTED, UNAVAILABLE,
        /** The resource admission queue is full; retry later. Distinct from the fixed record limit. */
        RESOURCE_LIMITED }
    public enum CancelStatus { ACCEPTED, DENIED, NOT_FOUND, INVALID_REQUEST, FINISHED, ALREADY_REQUESTED, UNSUPPORTED }
    public enum SignalStatus { SENT, DENIED, NOT_FOUND, INVALID_REQUEST, NOT_STARTED, FINISHED, UNSUPPORTED, FAILED }
    public enum ReadStatus { OK, DENIED, NOT_FOUND, INVALID_REQUEST, UNAVAILABLE }

    /** Implementations must check server-derived authority and resolve executable and cwd on this worker. */
    public interface Policy {
        Resolution authorizeAndResolve(JobSpec spec, long authorizationEpoch);
        /** Short, nonblocking current non-path authority check; deny by default. */
        default boolean authorizeReplay(JobSpec spec, long authorizationEpoch) { return false; }
    }
    public static final class Resolution {
        public final String executable, cwd;
        public Resolution(String executable, String cwd) { this.executable = executable; this.cwd = cwd; }
    }
    public static final class StartResult {
        public final StartStatus status;
        public final JobRecord.Snapshot job;
        /** Output positions of the returned record; null when no record was admitted or replayed. */
        public final JobOutputStore.Offsets output;
        private StartResult(StartStatus status, JobRecord.Snapshot job) { this(status, job, null); }
        private StartResult(StartStatus status, JobRecord.Snapshot job, JobOutputStore.Offsets output) {
            this.status = status; this.job = job; this.output = output;
        }
    }
    public static final class JobView {
        public final JobRecord.Snapshot job;
        public final JobOutputStore.Offsets output;
        private JobView(JobRegistry.Entry entry) { job = entry.record().snapshot(); output = entry.output().offsets(); }
        private JobView(JobRecord.Snapshot snapshot, JobRegistry.Entry entry) { job = snapshot; output = entry.output().offsets(); }
    }
    public static final class GetResult {
        public final ReadStatus status; public final JobView job;
        private GetResult(ReadStatus status, JobView job) { this.status = status; this.job = job; }
    }
    public static final class ListResult {
        public final ReadStatus status; public final List<JobView> jobs; public final Integer nextCursor;
        private ListResult(ReadStatus status, List<JobView> jobs, Integer nextCursor) {
            this.status = status; this.jobs = jobs; this.nextCursor = nextCursor;
        }
    }
    public static final class OutputResult {
        public final ReadStatus status; public final OutputReplayBuffer.ReadResult output; public final boolean finished, complete;
        private OutputResult(ReadStatus status, OutputReplayBuffer.ReadResult output, boolean finished, boolean complete) {
            this.status = status; this.output = output; this.finished = finished; this.complete = complete;
        }
    }

    /** Time between the graceful TERM and the forced KILL of a stopping job's process group. */
    static final long CANCEL_GRACE_MILLIS = 10000;

    private final JobRegistry mRegistry;
    private final AppShellJobAdapter mAdapter;
    private final Policy mPolicy;
    private final JobAuthority mAuthority;
    private final ThreadPoolExecutor mLaunchers;
    private final ScheduledThreadPoolExecutor mTimers;
    private final Map<String, Work> mWork = new HashMap<>();
    /** Both optional: without them every job launches as before and nothing is supervised. */
    private final ResourceAdmissionController mAdmission;
    private final JobResourceSupervisor mSupervisor;
    /** Optional: termination evidence and persistent history. */
    private final JobDiagnostics mDiagnostics;
    private boolean mStopping, mClosed;

    public JobCoordinator(JobRegistry registry, AppShellJobAdapter adapter, Policy policy, JobAuthority authority) {
        this(registry, adapter, new WorkerJobPolicy(policy), authority, JobIoPool.MAX_JOBS, null, null, null);
    }

    /** Jobs that carry a resource policy (other than UNRESTRICTED) go through {@code admission} and are watched by {@code supervisor}. */
    public JobCoordinator(JobRegistry registry, AppShellJobAdapter adapter, Policy policy, JobAuthority authority,
                          ResourceAdmissionController admission, JobResourceSupervisor supervisor) {
        this(registry, adapter, new WorkerJobPolicy(policy), authority, JobIoPool.MAX_JOBS, admission, supervisor, null);
    }

    /** As above, also recording termination evidence and history through {@code diagnostics}. */
    public JobCoordinator(JobRegistry registry, AppShellJobAdapter adapter, Policy policy, JobAuthority authority,
                          ResourceAdmissionController admission, JobResourceSupervisor supervisor, JobDiagnostics diagnostics) {
        this(registry, adapter, new WorkerJobPolicy(policy), authority, JobIoPool.MAX_JOBS, admission, supervisor, diagnostics);
    }

    JobCoordinator(JobRegistry registry, AppShellJobAdapter adapter, Policy policy, JobAuthority authority, int launchWorkers) {
        this(registry, adapter, policy, authority, launchWorkers, null, null, null);
    }

    JobCoordinator(JobRegistry registry, AppShellJobAdapter adapter, Policy policy, JobAuthority authority, int launchWorkers,
                   ResourceAdmissionController admission, JobResourceSupervisor supervisor) {
        this(registry, adapter, policy, authority, launchWorkers, admission, supervisor, null);
    }

    JobCoordinator(JobRegistry registry, AppShellJobAdapter adapter, Policy policy, JobAuthority authority, int launchWorkers,
                   ResourceAdmissionController admission, JobResourceSupervisor supervisor, JobDiagnostics diagnostics) {
        mAdmission = admission; mSupervisor = supervisor; mDiagnostics = diagnostics;
        if (registry == null || adapter == null || policy == null || authority == null) throw new IllegalArgumentException("Missing job service dependency");
        if (launchWorkers < 1 || launchWorkers > JobIoPool.MAX_JOBS) throw new IllegalArgumentException("Invalid launcher count");
        mRegistry = registry; mAdapter = adapter; mPolicy = policy; mAuthority = authority;
        mLaunchers = new ThreadPoolExecutor(launchWorkers, launchWorkers, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(JobIoPool.MAX_JOBS), task -> {
                Thread thread = new Thread(task, "TermuxJobLaunch"); thread.setDaemon(true); return thread;
            });
        mLaunchers.allowCoreThreadTimeOut(true);
        mTimers = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "TermuxJobTimer"); thread.setDaemon(true); return thread;
        });
        mTimers.setRemoveOnCancelPolicy(true);
    }

    /** Must run off the service/main thread; policy resolution may do filesystem I/O. */
    public StartResult start(JobSpec spec, JobAuthority.Lease lease) {
        if (spec == null) throw new IllegalArgumentException("Invalid request");
        if (!mAuthority.allows(lease, JobAuthority.Permission.EXECUTE)) return new StartResult(StartStatus.DENIED, null);
        long authorizationEpoch = lease.epoch();
        synchronized (this) {
            if (mStopping) return new StartResult(StartStatus.UNAVAILABLE, null);
            if (!mAuthority.allows(lease, JobAuthority.Permission.EXECUTE)) return new StartResult(StartStatus.DENIED, null);
            JobRegistry.Admission replay = mRegistry.replay(spec, authorizationEpoch);
            if (replay != null && replay.status == JobRegistry.Status.CONFLICT) return new StartResult(StartStatus.CONFLICT, null);
            if (replay != null) {
                final boolean allowed;
                try { allowed = mPolicy.authorizeReplay(spec, authorizationEpoch); }
                catch (SecurityException e) { return new StartResult(StartStatus.DENIED, null); }
                catch (RuntimeException e) { return new StartResult(StartStatus.UNAVAILABLE, null); }
                return allowed ? new StartResult(StartStatus.REPLAY, replay.snapshot(), replay.offsets()) :
                    new StartResult(StartStatus.DENIED, null);
            }
        }
        final Resolution resolution;
        try { resolution = mPolicy.authorizeAndResolve(spec, authorizationEpoch); }
        catch (SecurityException e) { return new StartResult(StartStatus.DENIED, null); }
        catch (RuntimeException e) { return new StartResult(StartStatus.UNAVAILABLE, null); }
        if (resolution == null) return new StartResult(StartStatus.DENIED, null);
        // Never accept a wall timeout that cannot terminate a live Android child safely.
        if (spec.timeoutMillis() != 0 && !mAdapter.ownsChildIdentity()) return new StartResult(StartStatus.UNSUPPORTED, null);
        // A hard limit that this device cannot enforce is refused up front, never dropped silently.
        final JobResourcePolicy resources = spec.resources();
        if (resources != null && resources.resolve(new JobResourcePolicy.Capabilities(mAdapter.ownsChildIdentity(), resources.addressSpaceBytes() == 0 ? 0 : mAdapter.minAddressSpaceBytes())).blocked)
            return new StartResult(StartStatus.UNSUPPORTED, null);
        final boolean heavy = mAdmission != null && resources != null && resources.profile() != JobResourcePolicy.Profile.UNRESTRICTED;
        synchronized (this) {
            if (mStopping) return new StartResult(StartStatus.UNAVAILABLE, null);
            if (!mAuthority.allows(lease, JobAuthority.Permission.EXECUTE)) return new StartResult(StartStatus.DENIED, null);
            if (heavy && !mAdmission.hasRoom()) return new StartResult(StartStatus.RESOURCE_LIMITED, null);
            JobRegistry.Admission admission = mRegistry.admit(spec, authorizationEpoch, 5000);
            if (admission.status != JobRegistry.Status.ACCEPTED) {
                if (admission.status == JobRegistry.Status.REPLAY) {
                    try { if (!mPolicy.authorizeReplay(spec, authorizationEpoch)) return new StartResult(StartStatus.DENIED, null); }
                    catch (SecurityException e) { return new StartResult(StartStatus.DENIED, null); }
                    catch (RuntimeException e) { return new StartResult(StartStatus.UNAVAILABLE, null); }
                }
                StartStatus status = admission.status == JobRegistry.Status.REPLAY ? StartStatus.REPLAY :
                    admission.status == JobRegistry.Status.CONFLICT ? StartStatus.CONFLICT : StartStatus.LIMIT_REACHED;
                return admission.snapshot() == null ? new StartResult(status, null) :
                    new StartResult(status, admission.snapshot(), admission.offsets());
            }
            pruneWork();
            Work work = new Work(admission.entry, spec, resolution, lease, heavy ? mAdmission.newTicket(resources) : null);
            mWork.put(admission.entry.record().snapshot().id, work);
            if (work.ticket == null) launch(work);
            else {
                ResourceAdmissionController.Result placed = mAdmission.submit(work.ticket, () -> launch(work));
                if (placed == ResourceAdmissionController.Result.GRANTED) launch(work);
                else if (placed == ResourceAdmissionController.Result.QUEUED) { if (mSupervisor != null) mSupervisor.wake(); }
                else if (placed == ResourceAdmissionController.Result.QUEUE_FULL) {
                    work.failQueued(); // unreachable while the lock orders hasRoom and submit, but never leave a record dangling
                    return new StartResult(StartStatus.RESOURCE_LIMITED, null);
                }
            }
            return new StartResult(StartStatus.ACCEPTED, admission.entry.record().snapshot(), admission.entry.output().offsets());
        }
    }

    /** Drops bookkeeping for jobs the registry has evicted, so it stays as bounded as the registry. Monitor held. */
    private void pruneWork() {
        for (java.util.Iterator<Map.Entry<String, Work>> it = mWork.entrySet().iterator(); it.hasNext();) {
            Map.Entry<String, Work> item = it.next();
            if (item.getValue().done && mRegistry.getRetained(item.getKey()) == null) it.remove();
        }
    }

    /** The resource policy a retained job was started with; null when it had none or the job is unknown. */
    public synchronized JobResourcePolicy resourcePolicy(String id) {
        Work work = id == null ? null : mWork.get(id);
        return work == null ? null : work.policy;
    }

    /** Hands an admitted job to the bounded launch workers; a job cancelled while it waited is skipped. */
    private synchronized void launch(Work work) {
        if (work.done || work.claimed) return;
        try { mLaunchers.execute(work); }
        catch (RejectedExecutionException e) { work.failQueued(); }
    }

    /**
     * PIDs of the unfinished children this coordinator owns, for process views. These are trusted roots: each was created by
     * this service's own launcher. Observation only; nothing here authorizes a signal.
     */
    public synchronized java.util.Set<Integer> ownedRootPids() {
        java.util.Set<Integer> pids = new java.util.HashSet<>();
        for (Work work : mWork.values()) {
            Integer pid = work.control.ownedPid();
            if (pid != null) pids.add(pid);
        }
        return pids;
    }

    /** Metadata of one retained job for in-process owners (services, UI); null when unknown. Never call with a client value. */
    public synchronized JobRecord.Snapshot localSnapshot(String id) {
        if (mClosed || !validId(id)) return null;
        JobRegistry.Entry entry = mRegistry.getRetained(id);
        return entry == null ? null : entry.record().snapshot();
    }

    /**
     * Runs {@code callback} once when the job reaches a terminal state, on the thread that completed it (immediately if it
     * already did). False when the job is unknown. Used by owners that react to an exit, for example a service restart policy.
     */
    public boolean onJobFinished(String id, Runnable callback) {
        if (callback == null) throw new IllegalArgumentException("Missing callback");
        Work work;
        synchronized (this) { work = validId(id) ? mWork.get(id) : null; }
        if (work == null) return false;
        work.control.onCompleted(callback);
        return true;
    }

    /** Observation-only PID of one running owned job, or null. Never use it to signal; there is no PID-based signalling. */
    public synchronized Integer ownedPid(String id) {
        Work work = id == null ? null : mWork.get(id);
        return work == null ? null : work.control.ownedPid();
    }

    /** One-based place in the resource admission queue, or 0 when the job is not waiting for resources. */
    public synchronized int queuePosition(String id) {
        Work work = id == null ? null : mWork.get(id);
        return work == null || work.ticket == null || mAdmission == null ? 0 : mAdmission.queuePosition(work.ticket);
    }

    /** True when running jobs can be cancelled and wall timeouts are accepted. */
    public boolean canStopRunningJobs() { return mAdapter.ownsChildIdentity(); }

    /** Scope checks must occur before calling; only the current epoch can access a job. */
    public CancelStatus cancel(String id, JobAuthority.Lease lease) {
        synchronized (this) {
            if (!mAuthority.allows(lease, JobAuthority.Permission.CANCEL)) return CancelStatus.DENIED;
            if (!validId(id)) return CancelStatus.INVALID_REQUEST;
            JobRegistry.Entry entry = mRegistry.get(id, lease.epoch());
            if (entry == null) return CancelStatus.NOT_FOUND;
            return cancelEntry(id, entry);
        }
    }

    // In-process views for the app's own UI. The device user acts here directly, so no IPC lease applies;
    // never call these with values taken from a client request.

    /** Every retained job, oldest first. */
    public synchronized List<JobView> localJobs() {
        List<JobView> jobs = new ArrayList<>();
        if (mClosed) return jobs;
        for (JobRegistry.Entry entry : mRegistry.retainedEntries()) jobs.add(new JobView(entry));
        return jobs;
    }

    /** Observe one retained job from Termux's own UI. */
    public synchronized JobView localJob(String id) {
        if (mClosed || !validId(id)) return null;
        JobRegistry.Entry entry = mRegistry.getRetained(id);
        return entry == null ? null : new JobView(entry);
    }

    /** Opt in to an app-private log from the local UI. */
    public synchronized JobLogStore.Capture localLogCapture(String id) {
        return mClosed || !validId(id) ? null : mRegistry.openLogCapture(id);
    }

    /** Retained output of any job; null when the job is unknown. */
    public synchronized OutputResult localOutput(String id, JobOutputStore.Stream stream, long offset, int limit) {
        if (mClosed || !validId(id) || stream == null || offset < 0 || limit < 1 || limit > OutputReplayBuffer.MAX_READ) return null;
        JobRegistry.Entry entry = mRegistry.getRetained(id);
        if (entry == null) return null;
        try {
            JobOutputStore.Read read = entry.output().readSnapshot(stream, offset, limit);
            return new OutputResult(ReadStatus.OK, read.data, read.finished, read.complete);
        } catch (IllegalArgumentException e) { return null; }
    }

    /** Cancels any retained job, including one started under an earlier consent epoch. */
    public synchronized CancelStatus localCancel(String id) {
        if (!validId(id)) return CancelStatus.INVALID_REQUEST;
        JobRegistry.Entry entry = mRegistry.getRetained(id);
        return entry == null ? CancelStatus.NOT_FOUND : cancelEntry(id, entry);
    }

    private CancelStatus cancelEntry(String id, JobRegistry.Entry entry) {
        Work work = mWork.get(id);
        if (work == null || JobRecord.isTerminal(entry.record().snapshot().state)) return CancelStatus.FINISHED;
        if (!work.claimed) {
            work.cancelQueued(); mLaunchers.remove(work); return CancelStatus.ACCEPTED;
        }
        switch (work.control.requestStop(JobRecord.StopReason.CANCEL)) {
            case ACCEPTED: return CancelStatus.ACCEPTED;
            case ALREADY_REQUESTED: return CancelStatus.ALREADY_REQUESTED;
            case UNSUPPORTED: return CancelStatus.UNSUPPORTED;
            default: return CancelStatus.FINISHED;
        }
    }

    /**
     * Signals a job of the current consent epoch through its owned handle. The job ID is the only target:
     * there is no PID parameter, so an observed or recycled PID can never be signalled.
     */
    public SignalStatus signal(String id, JobAuthority.Lease lease, int signal) {
        if (signal != OwnedChildProcess.SIGTERM && signal != OwnedChildProcess.SIGKILL && signal != OwnedChildProcess.SIGINT)
            return SignalStatus.INVALID_REQUEST;
        synchronized (this) {
            if (!mAuthority.allows(lease, JobAuthority.Permission.SIGNAL)) return SignalStatus.DENIED;
            if (!validId(id)) return SignalStatus.INVALID_REQUEST;
            JobRegistry.Entry entry = mRegistry.get(id, lease.epoch());
            if (entry == null) return SignalStatus.NOT_FOUND;
            Work work = mWork.get(id);
            if (work == null || JobRecord.isTerminal(entry.record().snapshot().state)) return SignalStatus.FINISHED;
            if (!work.claimed) return SignalStatus.NOT_STARTED;
            switch (work.control.signal(signal)) {
                case SENT: return SignalStatus.SENT;
                case NOT_STARTED: return SignalStatus.NOT_STARTED;
                case UNSUPPORTED: return SignalStatus.UNSUPPORTED;
                case FAILED: return SignalStatus.FAILED;
                default: return SignalStatus.FINISHED;
            }
        }
    }

    /** Current read consent permits metadata for retained jobs, including earlier consent epochs. */
    public synchronized GetResult get(String id, JobAuthority.Lease lease) {
        if (!mAuthority.allows(lease, JobAuthority.Permission.READ)) return new GetResult(ReadStatus.DENIED, null);
        if (mClosed) return new GetResult(ReadStatus.UNAVAILABLE, null);
        if (!validId(id)) return new GetResult(ReadStatus.INVALID_REQUEST, null);
        JobRegistry.Entry entry = mRegistry.getRetained(id);
        return entry == null ? new GetResult(ReadStatus.NOT_FOUND, null) : new GetResult(ReadStatus.OK, new JobView(entry));
    }

    /** Stable insertion-order page; retained records are never evicted during this registry lifetime. */
    public synchronized ListResult list(JobAuthority.Lease lease, int cursor, int limit, String workspaceId) {
        if (!mAuthority.allows(lease, JobAuthority.Permission.READ)) return listError(ReadStatus.DENIED);
        if (mClosed) return listError(ReadStatus.UNAVAILABLE);
        if (cursor < 0 || limit < 1 || limit > JobOutputStore.DEFAULT_RECORD_LIMIT ||
            (workspaceId != null && (workspaceId.isEmpty() || workspaceId.length() > 64))) return listError(ReadStatus.INVALID_REQUEST);
        List<JobView> matches = new ArrayList<>();
        for (JobRegistry.Entry entry : mRegistry.retainedEntries()) {
            JobRecord.Snapshot snapshot = entry.record().snapshot();
            if (workspaceId == null || workspaceId.equals(snapshot.workspaceId)) matches.add(new JobView(snapshot, entry));
        }
        if (cursor > matches.size()) return listError(ReadStatus.INVALID_REQUEST);
        int end = Math.min(matches.size(), cursor + limit);
        return new ListResult(ReadStatus.OK, Collections.unmodifiableList(new ArrayList<>(matches.subList(cursor, end))),
            end < matches.size() ? end : null);
    }

    /** Output requires its own consent; it is independent of metadata read permission. */
    public synchronized OutputResult readOutput(String id, JobAuthority.Lease lease, JobOutputStore.Stream stream, long offset, int limit) {
        if (!mAuthority.allows(lease, JobAuthority.Permission.OUTPUT)) return outputError(ReadStatus.DENIED);
        if (mClosed) return outputError(ReadStatus.UNAVAILABLE);
        if (!validId(id) || stream == null || offset < 0 || limit < 1 || limit > OutputReplayBuffer.MAX_READ)
            return outputError(ReadStatus.INVALID_REQUEST);
        JobRegistry.Entry entry = mRegistry.getRetained(id);
        if (entry == null) return outputError(ReadStatus.NOT_FOUND);
        try {
            JobOutputStore.Read read = entry.output().readSnapshot(stream, offset, limit);
            return new OutputResult(ReadStatus.OK, read.data, read.finished, read.complete);
        } catch (IllegalArgumentException e) { return outputError(ReadStatus.INVALID_REQUEST); }
    }

    private static boolean validId(String id) { return id != null && !id.isEmpty() && id.length() <= 128; }
    private static ListResult listError(ReadStatus status) { return new ListResult(status, Collections.emptyList(), null); }
    private static OutputResult outputError(ReadStatus status) { return new OutputResult(status, null, false, false); }

    /**
     * Stop admission, abandon queued work and ask owned running children to stop. Live children are
     * never forgotten or signalled by PID; without owned identity they keep running until they exit.
     */
    public synchronized void stopAccepting() {
        if (mStopping) return;
        mStopping = true;
        for (Work work : mWork.values()) {
            if (!work.claimed && !work.done) { work.failQueued(); mLaunchers.remove(work); }
            else if (work.claimed && work.control.canStop()) work.control.requestStop(JobRecord.StopReason.SHUTDOWN);
        }
        mLaunchers.shutdown();
    }

    /** Close only after all launched children have reported an outcome; false means ownership remains live. */
    public synchronized boolean closeIfIdle() {
        if (mClosed) return true;
        if (!mStopping) return false;
        for (Work work : mWork.values())
            if (!work.done || !JobRecord.isTerminal(work.entry.record().snapshot().state) || !work.entry.capture().isReleased()) return false;
        mClosed = true; mTimers.shutdown(); mRegistry.close(); mWork.clear();
        if (mSupervisor != null) mSupervisor.close();
        return true;
    }

    private final class Work implements Runnable {
        final JobRegistry.Entry entry;
        final OwnedProcessControl control;
        final JobAuthority.Lease lease;
        final ResourceAdmissionController.Ticket ticket;
        /** What the job asked for; kept after launch (the spec itself is dropped) so resource views can report it. */
        final JobResourcePolicy policy;
        JobSpec spec;
        Resolution resolution;
        boolean claimed, done;
        Work(JobRegistry.Entry entry, JobSpec spec, Resolution resolution, JobAuthority.Lease lease,
             ResourceAdmissionController.Ticket ticket) {
            this.entry = entry; this.spec = spec; this.resolution = resolution; this.lease = lease; this.ticket = ticket;
            this.policy = spec.resources();
            this.control = OwnedProcessControl.forAndroid(entry.record(), mTimers, CANCEL_GRACE_MILLIS, mAdapter.ownsChildIdentity());
            // Evidence first, while the supervisor still holds the job's last samples; then the reservation, whichever path
            // completes the job, and each only once.
            if (mDiagnostics != null) control.onCompleted(() -> mDiagnostics.finished(entry.record(), policy));
            if (ticket != null) control.onCompleted(() -> mAdmission.release(ticket));
        }
        @Override public void run() {
            synchronized (JobCoordinator.this) {
                if (done) return;
                claimed = true;
                if (!entry.record().begin()) { failQueued(); return; }
            }
            if (mDiagnostics != null) mDiagnostics.started(entry.record(), spec.resources());
            try {
                Resolution current = mPolicy.authorizeAndResolve(spec, entry.record().snapshot().authorizationEpoch);
                if (current == null || !Objects.equals(current.executable, resolution.executable) ||
                    !Objects.equals(current.cwd, resolution.cwd)) throw new SecurityException("Job authorization changed");
                // The lock orders this final check against shutdown. Launches past it are in
                // flight and may still complete after shutdown or revocation.
                synchronized (JobCoordinator.this) {
                    if (mStopping || !mAuthority.allows(lease, JobAuthority.Permission.EXECUTE))
                        throw new SecurityException("Job consent revoked or service stopping");
                }
                // Armed before launch so the wall time includes startup; a pending stop applies on attach.
                if (spec.timeoutMillis() != 0 && !control.scheduleTimeout(spec.timeoutMillis()))
                    throw new IllegalStateException("Job timeout unavailable");
                Process process = mAdapter.launchBegun(entry, spec, current.executable, current.cwd, control);
                if (mSupervisor != null && ticket != null && process instanceof OwnedChildProcess)
                    mSupervisor.track(entry.record(), control, (OwnedChildProcess) process, spec.resources());
            }
            catch (RuntimeException | Error e) {
                entry.capture().discardIfUnstarted();
                entry.record().complete(JobRecord.State.FAILED, null, JobRecord.Failure.START_FAILED, System.currentTimeMillis());
                control.completed();
                if (e instanceof Error) throw (Error) e;
            } finally { synchronized (JobCoordinator.this) { spec = null; resolution = null; done = true; } }
        }
        void cancelQueued() {
            done = true; spec = null; resolution = null;
            entry.record().requestStop(JobRecord.StopReason.CANCEL);
            entry.record().complete(JobRecord.State.CANCELLED, null, null, System.currentTimeMillis());
            entry.capture().discardIfUnstarted(); control.completed();
        }
        void failQueued() {
            done = true; spec = null; resolution = null;
            entry.record().complete(JobRecord.State.FAILED, null, JobRecord.Failure.START_FAILED, System.currentTimeMillis());
            entry.capture().discardIfUnstarted(); control.completed();
        }
    }
}

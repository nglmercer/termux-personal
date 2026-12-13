package com.termux.app.monitor;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import com.termux.R;
import com.termux.app.control.jobs.JobCoordinator;
import com.termux.app.control.jobs.JobLogStore;
import com.termux.app.control.jobs.JobOutputStore;
import com.termux.app.control.jobs.JobRecord;

import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.Date;
import java.util.Locale;

/** Displays either a live job or its saved output. */
public final class JobMonitorDialog {
    private static final int OUTPUT_BYTES = 16 * 1024;
    private static final long POLL_MILLIS = 1000;

    private final Context mContext;
    private final JobCoordinator mJobs;
    private final String mId;
    private final JobLogStore.Record mSaved;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mPoll = this::refresh;
    private final TextView mStatus;
    private final TextView mOutput;
    private final ScrollView mScroll;
    private final AlertDialog mDialog;
    private JobOutputStore.Stream mStream = JobOutputStore.Stream.STDOUT;
    private long mRenderedEnd = -1;
    private boolean mOutputFinished;

    public static AlertDialog show(Context context, JobCoordinator jobs, String id, Runnable openDetails, Runnable saveOutput) {
        return new JobMonitorDialog(context, jobs, id, openDetails, saveOutput, null).mDialog;
    }

    public static AlertDialog showSaved(Context context, JobLogStore.Record saved) {
        return new JobMonitorDialog(context, null, saved.jobId, null, null, saved).mDialog;
    }

    private JobMonitorDialog(Context context, JobCoordinator jobs, String id, Runnable openDetails, Runnable saveOutput,
                             JobLogStore.Record saved) {
        mContext = context;
        mJobs = jobs;
        mId = id;
        mSaved = saved;
        int padding = Math.round(16 * context.getResources().getDisplayMetrics().density);
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(padding, 0, padding, 0);

        mStatus = new TextView(context);
        mStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        panel.addView(mStatus);

        RadioGroup streams = new RadioGroup(context);
        streams.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton stdout = streamButton(streams, R.string.jobs_detail_stdout);
        streamButton(streams, R.string.jobs_detail_stderr);
        streams.check(stdout.getId());
        panel.addView(streams);

        mOutput = new TextView(context);
        mOutput.setTypeface(Typeface.MONOSPACE);
        mOutput.setTextIsSelectable(true);
        mOutput.setTextSize(13);
        mScroll = new ScrollView(context);
        mScroll.setFillViewport(true);
        mScroll.addView(mOutput);
        panel.addView(mScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        AlertDialog.Builder builder = new AlertDialog.Builder(context)
            .setTitle(saved == null ? R.string.jobs_live_output : R.string.jobs_saved_output)
            .setView(panel)
            .setNegativeButton(saved == null ? R.string.jobs_live_close : android.R.string.ok, null);
        if (openDetails != null) builder.setNeutralButton(R.string.jobs_live_details, (dialog, which) -> openDetails.run());
        if (saveOutput != null) builder.setPositiveButton(R.string.jobs_save_output, null);
        mDialog = builder.create();
        mDialog.setOnDismissListener(dialog -> mHandler.removeCallbacks(mPoll));
        streams.setOnCheckedChangeListener((group, checked) -> {
            mStream = checked == stdout.getId() ? JobOutputStore.Stream.STDOUT : JobOutputStore.Stream.STDERR;
            mRenderedEnd = -1;
            mOutputFinished = false;
            if (mSaved == null) refresh();
            else renderSavedStream();
        });
        mDialog.show();
        if (saveOutput != null) mDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> saveOutput.run());
        Window window = mDialog.getWindow();
        if (window != null) window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        if (saved == null) refresh();
        else {
            renderSavedStatus();
            renderSavedStream();
        }
    }

    private RadioButton streamButton(RadioGroup group, int label) {
        RadioButton button = new RadioButton(mContext);
        button.setId(View.generateViewId());
        button.setText(label);
        group.addView(button);
        return button;
    }

    private void refresh() {
        mHandler.removeCallbacks(mPoll);
        if (!mDialog.isShowing()) return;
        JobCoordinator.JobView view = mJobs.localJob(mId);
        if (view == null) {
            setStatus(mContext.getString(R.string.jobs_live_unavailable));
            return;
        }
        JobRecord.Snapshot job = view.job;
        String state = job.state.name().toLowerCase(Locale.ROOT);
        if (job.exitCode != null) state = mContext.getString(R.string.jobs_state_exit, state, job.exitCode);
        setStatus(mContext.getString(R.string.jobs_detail_state, state));

        boolean terminal = JobRecord.isTerminal(job.state);
        long end = mStream == JobOutputStore.Stream.STDOUT ? view.output.stdoutEndOffset : view.output.stderrEndOffset;
        if (end != mRenderedEnd || (terminal && !mOutputFinished)) {
            JobCoordinator.OutputResult tail = mJobs.localOutput(mId, mStream, Math.max(0, end - OUTPUT_BYTES), OUTPUT_BYTES);
            if (tail == null) {
                setStatus(mContext.getString(R.string.jobs_live_unavailable));
                return;
            }
            end = tail.output.endOffset;
            if (tail.output.nextOffset != mRenderedEnd || tail.finished != mOutputFinished) {
                renderOutput(tail);
                mRenderedEnd = tail.output.nextOffset;
                mOutputFinished = tail.finished;
            }
        }
        if (!terminal || !mOutputFinished || mRenderedEnd < end) mHandler.postDelayed(mPoll, POLL_MILLIS);
    }

    private void setStatus(String text) {
        if (!text.contentEquals(mStatus.getText())) mStatus.setText(text);
    }

    private void renderSavedStatus() {
        DateFormat dateTime = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM);
        String state = mSaved.state.name().toLowerCase(Locale.ROOT);
        if (mSaved.exitCode != null) state = mContext.getString(R.string.jobs_state_exit, state, mSaved.exitCode);
        StringBuilder text = new StringBuilder(mContext.getString(R.string.jobs_detail_state, state))
            .append('\n').append(mContext.getString(R.string.jobs_saved_at, dateTime.format(new Date(mSaved.savedAt))));
        if (mSaved.startedAt >= 0) text.append('\n').append(mContext.getString(R.string.jobs_saved_started,
            dateTime.format(new Date(mSaved.startedAt))));
        if (mSaved.endedAt >= 0) text.append('\n').append(mContext.getString(R.string.jobs_saved_ended,
            dateTime.format(new Date(mSaved.endedAt))));
        if (mSaved.durationMillis() >= 0) text.append('\n').append(mContext.getString(R.string.jobs_saved_duration,
            DateUtils.formatElapsedTime(mSaved.durationMillis() / 1000)));
        if (!mSaved.finished()) text.append('\n').append(mContext.getString(R.string.jobs_saved_checkpoint));
        else if (!mSaved.outputComplete) text.append('\n').append(mContext.getString(R.string.jobs_live_incomplete));
        setStatus(text.toString());
    }

    private void renderSavedStream() {
        JobLogStore.StreamLog log = mStream == JobOutputStore.Stream.STDOUT ? mSaved.stdout : mSaved.stderr;
        String text = new String(log.data, StandardCharsets.UTF_8);
        if (text.isEmpty()) text = mContext.getString(R.string.jobs_live_empty);
        if (log.offset > 0) text = mContext.getString(R.string.jobs_saved_truncated) + "\n" + text;
        mOutput.setText(text);
        mScroll.scrollTo(0, 0);
    }

    private void renderOutput(JobCoordinator.OutputResult tail) {
        boolean follow = mRenderedEnd == -1 || !mScroll.canScrollVertically(1);
        String text = new String(tail.output.data, StandardCharsets.UTF_8);
        if (text.isEmpty()) text = mContext.getString(tail.finished ? R.string.jobs_live_empty : R.string.jobs_live_waiting);
        if (tail.output.offset > 0) text = mContext.getString(R.string.jobs_detail_truncated) + "\n" + text;
        if (tail.finished && !tail.complete) text += "\n" + mContext.getString(R.string.jobs_live_incomplete);
        mOutput.setText(text);
        if (follow) mScroll.post(() -> {
            if (mDialog.isShowing()) mScroll.scrollTo(0, Math.max(0, mOutput.getHeight() - mScroll.getHeight()));
        });
    }
}

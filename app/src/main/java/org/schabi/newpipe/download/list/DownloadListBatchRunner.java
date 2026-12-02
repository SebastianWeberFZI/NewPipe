package org.schabi.newpipe.download.list;

import android.content.Context;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.schabi.newpipe.download.list.DownloadListBatchDownloader.Option;
import org.schabi.newpipe.download.list.DownloadListBatchDownloader.Status;

import java.util.List;

import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.subjects.BehaviorSubject;

/**
 * Runs a batch of {@link DownloadListBatchDownloader} outside of any activity, so that rotating
 * the screen or leaving the download list does not interrupt it. Only one batch runs at a time.
 * All methods must be called on the main thread.
 */
public final class DownloadListBatchRunner {
    private static DownloadListBatchRunner instance;

    private final BehaviorSubject<State> subject = BehaviorSubject.createDefault(State.IDLE);
    @Nullable
    private Disposable disposable;
    private boolean summaryPending = false;

    private DownloadListBatchRunner() {
    }

    @MainThread
    @NonNull
    public static DownloadListBatchRunner getInstance() {
        if (instance == null) {
            instance = new DownloadListBatchRunner();
        }
        return instance;
    }

    /**
     * The progress of the current (or last) batch.
     */
    public static final class State {
        static final State IDLE = new State(false, 0, 0, null, 0, 0, 0);

        private final boolean running;
        private final int done;
        private final int total;
        @Nullable
        private final String current;
        private final int started;
        private final int existing;
        private final int failed;

        State(final boolean running, final int done, final int total,
              @Nullable final String current,
              final int started, final int existing, final int failed) {
            this.running = running;
            this.done = done;
            this.total = total;
            this.current = current;
            this.started = started;
            this.existing = existing;
            this.failed = failed;
        }

        public boolean isRunning() {
            return running;
        }

        public int getDone() {
            return done;
        }

        public int getTotal() {
            return total;
        }

        /**
         * @return the title of the stream which is being processed right now, if any
         */
        @Nullable
        public String getCurrent() {
            return current;
        }

        public int getStarted() {
            return started;
        }

        public int getExisting() {
            return existing;
        }

        public int getFailed() {
            return failed;
        }
    }

    @NonNull
    public Observable<State> observe() {
        return subject.hide();
    }

    public boolean isRunning() {
        return disposable != null && !disposable.isDisposed();
    }

    /**
     * Starts downloading all of the given items, unless a batch is already running. Items whose
     * download has been started (or which already exist on disk) are removed from the list.
     *
     * @param context any context
     * @param items   the items to download
     * @param option  what to download
     */
    @MainThread
    public void start(@NonNull final Context context,
                      @NonNull final List<DownloadListItem> items,
                      @NonNull final Option option) {
        if (isRunning() || items.isEmpty()) {
            return;
        }
        final Context appContext = context.getApplicationContext();
        final DownloadListManager manager = DownloadListManager.getInstance(appContext);
        final int total = items.size();
        final int[] counts = new int[Status.values().length];
        summaryPending = false;
        subject.onNext(new State(true, 0, total, items.get(0).getTitle(), 0, 0, 0));

        disposable = DownloadListBatchDownloader.downloadAll(appContext, items, option)
                .subscribe(result -> {
                    counts[result.getStatus().ordinal()]++;
                    if (result.getStatus() != Status.FAILED) {
                        manager.remove(result.getItem());
                    }
                    int done = 0;
                    for (final int count : counts) {
                        done += count;
                    }
                    subject.onNext(new State(true, done, total,
                            done < total ? items.get(done).getTitle() : null,
                            counts[Status.STARTED.ordinal()],
                            counts[Status.ALREADY_EXISTS.ordinal()],
                            counts[Status.FAILED.ordinal()]));
                }, throwable -> finish(counts), () -> finish(counts));
    }

    /**
     * Stops starting further downloads. Downloads which have already been started go on.
     */
    @MainThread
    public void cancel() {
        if (disposable != null) {
            disposable.dispose();
            disposable = null;
        }
        final State last = subject.getValue();
        if (last != null && last.isRunning()) {
            summaryPending = true;
            subject.onNext(new State(false, last.done, last.total, null,
                    last.started, last.existing, last.failed));
        }
    }

    /**
     * @return {@code true} exactly once after a batch ended, so that only one screen shows the
     * summary
     */
    @MainThread
    public boolean consumeSummary() {
        final boolean pending = summaryPending;
        summaryPending = false;
        return pending;
    }

    private void finish(@NonNull final int[] counts) {
        disposable = null;
        summaryPending = true;
        final State last = subject.getValue();
        subject.onNext(new State(false,
                last == null ? 0 : last.done,
                last == null ? 0 : last.total,
                null,
                counts[Status.STARTED.ordinal()],
                counts[Status.ALREADY_EXISTS.ordinal()],
                counts[Status.FAILED.ordinal()]));
    }
}

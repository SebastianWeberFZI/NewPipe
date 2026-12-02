package org.schabi.newpipe.download.list;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONException;
import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.util.StreamTypeUtil;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.subjects.BehaviorSubject;

/**
 * Keeps the list of streams the user wants to download later, persisted in a private
 * {@link SharedPreferences} file, so that it survives app restarts.
 * <p>
 * All methods are synchronized and can be called from any thread; observers registered through
 * {@link #observe()} receive an immutable snapshot every time the list changes.
 * </p>
 */
public final class DownloadListManager {
    private static final String TAG = "DownloadListManager";
    private static final boolean DEBUG = MainActivity.DEBUG;

    private static final String PREFS_NAME = "download_list";
    private static final String KEY_ITEMS = "items";

    private static volatile DownloadListManager instance;

    private final SharedPreferences prefs;
    private final List<DownloadListItem> items = new ArrayList<>();
    private final BehaviorSubject<List<DownloadListItem>> subject;

    private DownloadListManager(@NonNull final Context context) {
        prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        load();
        subject = BehaviorSubject.createDefault(snapshot());
    }

    @NonNull
    public static DownloadListManager getInstance(@NonNull final Context context) {
        if (instance == null) {
            synchronized (DownloadListManager.class) {
                if (instance == null) {
                    instance = new DownloadListManager(context);
                }
            }
        }
        return instance;
    }

    /**
     * @return an observable emitting the current list immediately and then on every change
     */
    @NonNull
    public Observable<List<DownloadListItem>> observe() {
        return subject.hide();
    }

    @NonNull
    public synchronized List<DownloadListItem> getItems() {
        return snapshot();
    }

    public synchronized int size() {
        return items.size();
    }

    /**
     * Adds a stream to the end of the list, unless it is already contained or it is a live
     * stream (which can't be downloaded).
     *
     * @param item the stream to add
     * @return {@code true} if the stream was added
     */
    public synchronized boolean add(@NonNull final StreamInfoItem item) {
        final boolean added = addInternal(item);
        if (added) {
            persistAndNotify();
        }
        return added;
    }

    /**
     * Adds all of the given streams which are not yet in the list, see {@link #add}.
     *
     * @param newItems the streams to add
     * @return the number of streams which were actually added
     */
    public synchronized int addAll(@NonNull final Collection<StreamInfoItem> newItems) {
        int added = 0;
        for (final StreamInfoItem item : newItems) {
            if (addInternal(item)) {
                added++;
            }
        }
        if (added > 0) {
            persistAndNotify();
        }
        return added;
    }

    public synchronized void remove(@NonNull final DownloadListItem item) {
        boolean changed = false;
        for (int i = items.size() - 1; i >= 0; i--) {
            if (items.get(i).isSameStream(item)) {
                items.remove(i);
                changed = true;
            }
        }
        if (changed) {
            persistAndNotify();
        }
    }

    public synchronized void move(final int from, final int to) {
        if (from < 0 || to < 0 || from >= items.size() || to >= items.size() || from == to) {
            return;
        }
        items.add(to, items.remove(from));
        persistAndNotify();
    }

    public synchronized void clear() {
        if (!items.isEmpty()) {
            items.clear();
            persistAndNotify();
        }
    }

    private boolean addInternal(@NonNull final StreamInfoItem streamInfoItem) {
        if (streamInfoItem.getUrl() == null
                || StreamTypeUtil.isLiveStream(streamInfoItem.getStreamType())) {
            return false;
        }
        final DownloadListItem newItem = DownloadListItem.from(streamInfoItem);
        for (final DownloadListItem existing : items) {
            if (existing.isSameStream(newItem)) {
                return false;
            }
        }
        items.add(newItem);
        return true;
    }

    @NonNull
    private List<DownloadListItem> snapshot() {
        return Collections.unmodifiableList(new ArrayList<>(items));
    }

    private void persistAndNotify() {
        final JSONArray array = new JSONArray();
        try {
            for (final DownloadListItem item : items) {
                array.put(item.toJson());
            }
        } catch (final JSONException e) {
            Log.e(TAG, "Could not serialize the download list", e);
            return;
        }
        prefs.edit().putString(KEY_ITEMS, array.toString()).apply();
        subject.onNext(snapshot());
    }

    private void load() {
        items.clear();
        final String json = prefs.getString(KEY_ITEMS, null);
        if (json == null || json.isEmpty()) {
            return;
        }
        try {
            final JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                items.add(DownloadListItem.fromJson(array.getJSONObject(i)));
            }
        } catch (final JSONException e) {
            Log.e(TAG, "Could not restore the download list, starting with an empty one", e);
            items.clear();
        }
        if (DEBUG) {
            Log.d(TAG, "Restored " + items.size() + " items");
        }
    }
}

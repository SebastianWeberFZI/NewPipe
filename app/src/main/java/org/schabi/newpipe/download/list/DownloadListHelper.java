package org.schabi.newpipe.download.list;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.material.snackbar.Snackbar;

import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor.InfoItemsPage;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.playlist.PlaylistInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;

import java.util.ArrayList;
import java.util.List;

import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;

/**
 * Small helpers to add streams to the {@link DownloadListManager download list} from the
 * various places of the app and to open the {@link DownloadListActivity}.
 */
public final class DownloadListHelper {
    private DownloadListHelper() {
    }

    public static void openDownloadList(@NonNull final Context context) {
        final Intent intent = new Intent(context, DownloadListActivity.class);
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        context.startActivity(intent);
    }

    /**
     * Adds a single stream to the download list and informs the user about it.
     *
     * @param fragment the fragment the action was triggered from
     * @param item     the stream to add
     */
    public static void addToDownloadList(@NonNull final Fragment fragment,
                                         @NonNull final StreamInfoItem item) {
        final Context context = fragment.requireContext();
        final DownloadListManager manager = DownloadListManager.getInstance(context);
        final boolean added = manager.add(item);
        showFeedback(fragment.getView(), context, added
                ? context.getString(R.string.download_list_added_one)
                : context.getString(R.string.download_list_already_contained));
    }

    /**
     * Adds many streams to the download list and informs the user about how many were added.
     *
     * @param view    a view to anchor the snackbar to, or {@code null} to show a toast
     * @param context any context
     * @param items   the streams to add
     */
    public static void addAllToDownloadList(@Nullable final View view,
                                            @NonNull final Context context,
                                            @NonNull final List<StreamInfoItem> items) {
        final int added = DownloadListManager.getInstance(context).addAll(items);
        showFeedback(view, context, context.getResources().getQuantityString(
                R.plurals.download_list_added_many, added, added));
    }

    private static void showFeedback(@Nullable final View view,
                                     @NonNull final Context context,
                                     @NonNull final String message) {
        if (view == null || !view.isAttachedToWindow()) {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
            return;
        }
        Snackbar.make(view, message, Snackbar.LENGTH_LONG)
                .setAction(R.string.download_list_show, v -> openDownloadList(v.getContext()))
                .show();
    }

    /**
     * Extracts the stream items out of a list of generic info items.
     *
     * @param infoItems info items, e.g. those currently shown in a list
     * @return only the stream items, in the same order
     */
    @NonNull
    public static List<StreamInfoItem> filterStreams(
            @NonNull final List<? extends InfoItem> infoItems) {
        final List<StreamInfoItem> streams = new ArrayList<>(infoItems.size());
        for (final InfoItem infoItem : infoItems) {
            if (infoItem instanceof StreamInfoItem) {
                streams.add((StreamInfoItem) infoItem);
            }
        }
        return streams;
    }

    /**
     * Loads all of the remaining pages of a remote playlist, starting at {@code nextPage}.
     *
     * @param serviceId the service of the playlist
     * @param url       the url of the playlist
     * @param nextPage  the first page which has not been loaded yet (may be {@code null} or
     *                  invalid if everything has already been loaded)
     * @return a single emitting the streams of all remaining pages, subscribed on the io scheduler
     */
    @NonNull
    public static Single<List<StreamInfoItem>> loadRemainingPlaylistItems(
            final int serviceId,
            @NonNull final String url,
            @Nullable final Page nextPage) {
        return Single.fromCallable(() -> {
            final List<StreamInfoItem> result = new ArrayList<>();
            Page page = nextPage;
            while (Page.isValid(page)) {
                final InfoItemsPage<StreamInfoItem> itemsPage =
                        PlaylistInfo.getMoreItems(NewPipe.getService(serviceId), url, page);
                result.addAll(itemsPage.getItems());
                page = itemsPage.getNextPage();
            }
            return result;
        }).subscribeOn(Schedulers.io());
    }
}

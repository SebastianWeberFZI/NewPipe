package org.schabi.newpipe.download.list;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.Toast;

import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.PreferenceManager;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.nononsenseapps.filepicker.Utils;

import org.schabi.newpipe.R;
import org.schabi.newpipe.databinding.ActivityDownloadListBinding;
import org.schabi.newpipe.download.list.DownloadListBatchDownloader.Option;
import org.schabi.newpipe.streams.io.NoFileManagerSafeGuard;
import org.schabi.newpipe.streams.io.StoredDirectoryHelper;
import org.schabi.newpipe.util.DeviceUtils;
import org.schabi.newpipe.util.FilePickerActivityHelper;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.util.PermissionHelper;
import org.schabi.newpipe.util.ThemeHelper;
import org.schabi.newpipe.views.FocusOverlayView;

import java.util.ArrayList;
import java.util.List;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;

/**
 * Shows the download list: streams collected via the long-press menu or from playlists, which
 * can then be downloaded all at once with a single quality choice.
 */
public class DownloadListActivity extends AppCompatActivity
        implements DownloadListAdapter.Listener {
    private static final String TAG = "DownloadListActivity";
    private static final String PREF_LAST_QUALITY = "download_list_last_quality";
    private static final int STORAGE_PERMISSION_REQUEST_CODE = 780;

    /**
     * The fixed resolutions offered for videos, in addition to the default resolution set in the
     * video &amp; audio settings and to the best resolution.
     */
    private static final String[] VIDEO_RESOLUTIONS = {"1080p", "720p", "480p", "360p"};

    private ActivityDownloadListBinding binding;
    private DownloadListAdapter adapter;
    private DownloadListManager manager;
    private SharedPreferences prefs;
    private final DownloadListBatchRunner runner = DownloadListBatchRunner.getInstance();
    private final CompositeDisposable disposables = new CompositeDisposable();
    @Nullable
    private Option pendingOption;
    private int itemCount = 0;
    /** While an entry is being dragged, the adapter is the source of truth for the order. */
    private boolean dragging = false;

    private final ActivityResultLauncher<Intent> pickFolderLauncher =
            registerForActivityResult(new StartActivityForResult(), this::onFolderPicked);

    @Override
    protected void onCreate(@Nullable final Bundle savedInstanceState) {
        ThemeHelper.setTheme(this);
        super.onCreate(savedInstanceState);

        binding = ActivityDownloadListBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        setSupportActionBar(binding.toolbarLayout.toolbar);
        final ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
            actionBar.setDisplayHomeAsUpEnabled(true);
            actionBar.setTitle(R.string.download_list_title);
            actionBar.setDisplayShowTitleEnabled(true);
        }

        prefs = PreferenceManager.getDefaultSharedPreferences(this);
        manager = DownloadListManager.getInstance(this);
        adapter = new DownloadListAdapter(this);

        binding.itemsList.setLayoutManager(new LinearLayoutManager(this));
        binding.itemsList.setAdapter(adapter);
        new ItemTouchHelper(new TouchCallback()).attachToRecyclerView(binding.itemsList);

        binding.downloadAllButton.setOnClickListener(v -> onDownloadAllClicked());
        binding.cancelButton.setOnClickListener(v -> runner.cancel());

        disposables.add(manager.observe()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::onListChanged));
        // the batch keeps running when this screen is rotated or closed
        disposables.add(runner.observe()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::onBatchStateChanged));

        if (DeviceUtils.isTv(this)) {
            FocusOverlayView.setupFocusObserver(this);
        }
    }

    @Override
    protected void onDestroy() {
        disposables.dispose();
        binding = null;
        super.onDestroy();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Menu
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public boolean onCreateOptionsMenu(final Menu menu) {
        getMenuInflater().inflate(R.menu.menu_download_list, menu);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(final Menu menu) {
        final MenuItem clearItem = menu.findItem(R.id.menu_item_clear_download_list);
        if (clearItem != null) {
            clearItem.setVisible(itemCount > 0 && !isBatchRunning());
        }
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull final MenuItem item) {
        final int itemId = item.getItemId();
        if (itemId == android.R.id.home) {
            finish();
            return true;
        } else if (itemId == R.id.menu_item_open_downloads) {
            NavigationHelper.openDownloads(this);
            return true;
        } else if (itemId == R.id.menu_item_clear_download_list) {
            new AlertDialog.Builder(this)
                    .setMessage(R.string.download_list_clear_confirm)
                    .setPositiveButton(R.string.download_list_clear,
                            (dialog, which) -> manager.clear())
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // List
    //////////////////////////////////////////////////////////////////////////*/

    private void onListChanged(@NonNull final List<DownloadListItem> items) {
        if (binding == null) {
            return;
        }
        itemCount = items.size();
        if (!dragging) {
            adapter.submit(items);
        }
        binding.emptyView.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        binding.itemsList.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        updateDownloadButton();
        invalidateOptionsMenu();
    }

    private void updateDownloadButton() {
        binding.downloadAllButton.setEnabled(itemCount > 0 && !isBatchRunning());
        binding.downloadAllButton.setText(itemCount > 0
                ? getString(R.string.download_list_download_all_count, itemCount)
                : getString(R.string.download_list_download_all));
    }

    @Override
    public void onItemClicked(@NonNull final DownloadListItem item) {
        NavigationHelper.openVideoDetail(this, item.getServiceId(), item.getUrl(),
                item.getTitle(), null, false);
    }

    @Override
    public void onRemoveClicked(@NonNull final DownloadListItem item) {
        manager.remove(item);
    }

    /**
     * Swipe an entry to remove it, long-press and drag it to change the order.
     */
    private final class TouchCallback extends ItemTouchHelper.SimpleCallback {
        TouchCallback() {
            super(ItemTouchHelper.UP | ItemTouchHelper.DOWN,
                    ItemTouchHelper.START | ItemTouchHelper.END);
        }

        @Override
        public boolean isLongPressDragEnabled() {
            return adapter.isEnabled();
        }

        @Override
        public boolean isItemViewSwipeEnabled() {
            return adapter.isEnabled();
        }

        @Override
        public boolean onMove(@NonNull final RecyclerView recyclerView,
                              @NonNull final RecyclerView.ViewHolder source,
                              @NonNull final RecyclerView.ViewHolder target) {
            final int from = source.getBindingAdapterPosition();
            final int to = target.getBindingAdapterPosition();
            if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) {
                return false;
            }
            adapter.moveItem(from, to);
            manager.move(from, to);
            return true;
        }

        @Override
        public void onSelectedChanged(@Nullable final RecyclerView.ViewHolder viewHolder,
                                      final int actionState) {
            super.onSelectedChanged(viewHolder, actionState);
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                dragging = true;
            }
        }

        @Override
        public void clearView(@NonNull final RecyclerView recyclerView,
                              @NonNull final RecyclerView.ViewHolder viewHolder) {
            super.clearView(recyclerView, viewHolder);
            if (dragging) {
                dragging = false;
                adapter.submit(manager.getItems());
            }
        }

        @Override
        public void onSwiped(@NonNull final RecyclerView.ViewHolder viewHolder,
                             final int direction) {
            final int position = viewHolder.getBindingAdapterPosition();
            if (position != RecyclerView.NO_POSITION) {
                manager.remove(adapter.getItem(position));
            }
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Batch download
    //////////////////////////////////////////////////////////////////////////*/

    private boolean isBatchRunning() {
        return runner.isRunning();
    }

    private void onDownloadAllClicked() {
        if (itemCount == 0 || isBatchRunning()) {
            return;
        }
        if (!PermissionHelper.checkStoragePermissions(this, STORAGE_PERMISSION_REQUEST_CODE)) {
            return; // onRequestPermissionsResult will continue
        }
        showQualityDialog();
    }

    @Override
    public void onRequestPermissionsResult(final int requestCode,
                                           @NonNull final String[] permissions,
                                           @NonNull final int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != STORAGE_PERMISSION_REQUEST_CODE) {
            return;
        }
        for (final int result : grantResults) {
            if (result != PackageManager.PERMISSION_GRANTED) {
                return;
            }
        }
        showQualityDialog();
    }

    private void showQualityDialog() {
        final List<String> labels = new ArrayList<>();
        final List<Option> options = new ArrayList<>();
        labels.add(getString(R.string.download_list_quality_default));
        options.add(Option.video(null));
        labels.add(getString(R.string.download_list_quality_video,
                getString(R.string.best_resolution)));
        options.add(Option.video(getString(R.string.best_resolution_key)));
        for (final String resolution : VIDEO_RESOLUTIONS) {
            labels.add(getString(R.string.download_list_quality_video, resolution));
            options.add(Option.video(resolution));
        }
        labels.add(getString(R.string.download_list_quality_audio));
        options.add(Option.audio());

        final int lastChoice = prefs.getInt(PREF_LAST_QUALITY, 0);
        final int[] checked = {lastChoice >= 0 && lastChoice < options.size() ? lastChoice : 0};

        new AlertDialog.Builder(this)
                .setTitle(getResources().getQuantityString(
                        R.plurals.download_list_quality_title, itemCount, itemCount))
                .setSingleChoiceItems(labels.toArray(new String[0]), checked[0],
                        (dialog, which) -> {
                            checked[0] = which;
                        })
                .setPositiveButton(R.string.download, (dialog, which) -> {
                    prefs.edit().putInt(PREF_LAST_QUALITY, checked[0]).apply();
                    startBatchOrPickFolder(options.get(checked[0]));
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void startBatchOrPickFolder(@NonNull final Option option) {
        if (DownloadListBatchDownloader.getUsableStorage(this, option.isAudioOnly()) != null) {
            startBatch(option);
            return;
        }
        // no (valid) default folder: let the user pick one, like the download dialog does
        pendingOption = option;
        Toast.makeText(this, R.string.no_dir_yet, Toast.LENGTH_LONG).show();
        NoFileManagerSafeGuard.launchSafe(pickFolderLauncher,
                StoredDirectoryHelper.getPicker(this), TAG, this);
    }

    private void onFolderPicked(@NonNull final ActivityResult result) {
        final Option option = pendingOption;
        pendingOption = null;
        if (option == null || result.getResultCode() != RESULT_OK
                || result.getData() == null || result.getData().getData() == null) {
            return;
        }

        Uri uri = result.getData().getData();
        if (FilePickerActivityHelper.isOwnFileUri(this, uri)) {
            uri = Uri.fromFile(Utils.getFileForUri(uri));
        } else {
            grantUriPermission(getPackageName(), uri, StoredDirectoryHelper.PERMISSION_FLAGS);
        }
        prefs.edit().putString(getString(option.isAudioOnly()
                ? R.string.download_path_audio_key
                : R.string.download_path_video_key), uri.toString()).apply();

        // this also takes the persistable permission of a SAF folder
        if (DownloadListBatchDownloader.getUsableStorage(this, option.isAudioOnly()) == null) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.general_error)
                    .setMessage(R.string.error_path_creation)
                    .setPositiveButton(R.string.ok, null)
                    .show();
            return;
        }
        startBatch(option);
    }

    private void startBatch(@NonNull final Option option) {
        runner.start(this, manager.getItems(), option);
    }

    private void onBatchStateChanged(@NonNull final DownloadListBatchRunner.State state) {
        if (binding == null) {
            return;
        }
        final boolean running = state.isRunning();
        binding.progressContainer.setVisibility(running ? View.VISIBLE : View.GONE);
        binding.cancelButton.setVisibility(running ? View.VISIBLE : View.GONE);
        adapter.setEnabled(!running);
        updateDownloadButton();
        invalidateOptionsMenu();

        if (running) {
            binding.progressBar.setMax(Math.max(state.getTotal(), 1));
            binding.progressBar.setProgress(state.getDone());
            final String progress = getString(R.string.download_list_progress,
                    state.getDone(), state.getTotal());
            binding.progressText.setText(state.getCurrent() == null
                    ? progress : progress + "\n" + state.getCurrent());
        } else if (runner.consumeSummary()) {
            showSummary(state);
        }
    }

    private void showSummary(@NonNull final DownloadListBatchRunner.State state) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        final int started = state.getStarted();
        final int existing = state.getExisting();
        final int failed = state.getFailed();

        final StringBuilder message = new StringBuilder(getResources().getQuantityString(
                R.plurals.download_list_summary_started, started, started));
        if (existing > 0) {
            message.append('\n').append(getResources().getQuantityString(
                    R.plurals.download_list_summary_exists, existing, existing));
        }
        if (failed > 0) {
            message.append('\n').append(getResources().getQuantityString(
                    R.plurals.download_list_summary_failed, failed, failed));
        }

        final AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(R.string.download_list_title)
                .setMessage(message)
                .setNegativeButton(R.string.ok, null);
        if (started > 0) {
            builder.setPositiveButton(R.string.downloads,
                    (dialog, which) -> NavigationHelper.openDownloads(this));
        }
        builder.show();
    }
}

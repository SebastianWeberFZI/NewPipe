package org.schabi.newpipe.download.list;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import org.schabi.newpipe.databinding.DownloadListItemBinding;
import org.schabi.newpipe.util.Localization;
import org.schabi.newpipe.util.image.CoilHelper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Shows the entries of the download list. The adapter keeps its own copy of the list, so that
 * items can be moved around while dragging before the new order is persisted.
 */
public class DownloadListAdapter extends RecyclerView.Adapter<DownloadListAdapter.ViewHolder> {

    /**
     * Receives the user interactions with a single entry.
     */
    public interface Listener {
        void onItemClicked(@NonNull DownloadListItem item);

        void onRemoveClicked(@NonNull DownloadListItem item);
    }

    @NonNull
    private final Listener listener;
    @NonNull
    private List<DownloadListItem> items = new ArrayList<>();
    private boolean enabled = true;

    public DownloadListAdapter(@NonNull final Listener listener) {
        this.listener = listener;
    }

    /**
     * Replaces the shown items, animating the differences.
     *
     * @param newItems the new list content
     */
    public void submit(@NonNull final List<DownloadListItem> newItems) {
        final List<DownloadListItem> oldItems = items;
        final List<DownloadListItem> copy = new ArrayList<>(newItems);
        final DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override
            public int getOldListSize() {
                return oldItems.size();
            }

            @Override
            public int getNewListSize() {
                return copy.size();
            }

            @Override
            public boolean areItemsTheSame(final int oldPos, final int newPos) {
                return oldItems.get(oldPos).isSameStream(copy.get(newPos));
            }

            @Override
            public boolean areContentsTheSame(final int oldPos, final int newPos) {
                return oldItems.get(oldPos).equals(copy.get(newPos));
            }
        });
        items = copy;
        diff.dispatchUpdatesTo(this);
    }

    /**
     * Moves an item locally, used while the user is dragging it.
     *
     * @param from the current position
     * @param to   the new position
     */
    public void moveItem(final int from, final int to) {
        if (from < 0 || to < 0 || from >= items.size() || to >= items.size()) {
            return;
        }
        if (from < to) {
            for (int i = from; i < to; i++) {
                Collections.swap(items, i, i + 1);
            }
        } else {
            for (int i = from; i > to; i--) {
                Collections.swap(items, i, i - 1);
            }
        }
        notifyItemMoved(from, to);
    }

    @NonNull
    public DownloadListItem getItem(final int position) {
        return items.get(position);
    }

    /**
     * @param isEnabled whether the entries can be clicked and removed (they are disabled while
     *                  the downloads are being started)
     */
    public void setEnabled(final boolean isEnabled) {
        if (this.enabled != isEnabled) {
            this.enabled = isEnabled;
            notifyItemRangeChanged(0, items.size());
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull final ViewGroup parent, final int viewType) {
        return new ViewHolder(DownloadListItemBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull final ViewHolder holder, final int position) {
        final DownloadListItem item = items.get(position);
        final DownloadListItemBinding binding = holder.binding;

        binding.itemVideoTitleView.setText(item.getTitle());
        binding.itemUploaderView.setText(item.getUploader());
        binding.itemUploaderView.setVisibility(
                item.getUploader() == null ? View.GONE : View.VISIBLE);
        if (item.getDuration() > 0) {
            binding.itemDurationView.setText(Localization.getDurationString(item.getDuration()));
            binding.itemDurationView.setVisibility(View.VISIBLE);
        } else {
            binding.itemDurationView.setVisibility(View.GONE);
        }
        CoilHelper.INSTANCE.loadThumbnail(binding.itemThumbnailView, item.getThumbnailUrl());

        binding.itemRoot.setEnabled(enabled);
        binding.itemRemoveButton.setEnabled(enabled);
        binding.itemRoot.setOnClickListener(v -> {
            final int pos = holder.getBindingAdapterPosition();
            if (enabled && pos != RecyclerView.NO_POSITION) {
                listener.onItemClicked(items.get(pos));
            }
        });
        binding.itemRemoveButton.setOnClickListener(v -> {
            final int pos = holder.getBindingAdapterPosition();
            if (enabled && pos != RecyclerView.NO_POSITION) {
                listener.onRemoveClicked(items.get(pos));
            }
        });
    }

    public static final class ViewHolder extends RecyclerView.ViewHolder {
        private final DownloadListItemBinding binding;

        ViewHolder(@NonNull final DownloadListItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}

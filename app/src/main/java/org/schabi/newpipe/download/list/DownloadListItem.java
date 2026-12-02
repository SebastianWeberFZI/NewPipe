package org.schabi.newpipe.download.list;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.util.image.ImageStrategy;

import java.util.Objects;

/**
 * A single entry of the download list: the minimal information needed to show the stream
 * in the list and to fetch its {@link org.schabi.newpipe.extractor.stream.StreamInfo} later,
 * when the downloads are actually started.
 */
public final class DownloadListItem {
    private static final String KEY_SERVICE_ID = "serviceId";
    private static final String KEY_URL = "url";
    private static final String KEY_TITLE = "title";
    private static final String KEY_UPLOADER = "uploader";
    private static final String KEY_DURATION = "duration";
    private static final String KEY_THUMBNAIL = "thumbnail";

    private final int serviceId;
    @NonNull
    private final String url;
    @NonNull
    private final String title;
    @Nullable
    private final String uploader;
    private final long duration;
    @Nullable
    private final String thumbnailUrl;

    public DownloadListItem(final int serviceId,
                            @NonNull final String url,
                            @NonNull final String title,
                            @Nullable final String uploader,
                            final long duration,
                            @Nullable final String thumbnailUrl) {
        this.serviceId = serviceId;
        this.url = url;
        this.title = title;
        this.uploader = uploader;
        this.duration = duration;
        this.thumbnailUrl = thumbnailUrl;
    }

    @NonNull
    public static DownloadListItem from(@NonNull final StreamInfoItem item) {
        return new DownloadListItem(
                item.getServiceId(),
                item.getUrl(),
                item.getName() == null ? item.getUrl() : item.getName(),
                item.getUploaderName(),
                item.getDuration(),
                ImageStrategy.choosePreferredImage(item.getThumbnails()));
    }

    public int getServiceId() {
        return serviceId;
    }

    @NonNull
    public String getUrl() {
        return url;
    }

    @NonNull
    public String getTitle() {
        return title;
    }

    @Nullable
    public String getUploader() {
        return uploader;
    }

    public long getDuration() {
        return duration;
    }

    @Nullable
    public String getThumbnailUrl() {
        return thumbnailUrl;
    }

    /**
     * @param other another item
     * @return whether both items point to the same stream (same service and same URL)
     */
    public boolean isSameStream(@NonNull final DownloadListItem other) {
        return serviceId == other.serviceId && url.equals(other.url);
    }

    @NonNull
    JSONObject toJson() throws JSONException {
        final JSONObject json = new JSONObject();
        json.put(KEY_SERVICE_ID, serviceId);
        json.put(KEY_URL, url);
        json.put(KEY_TITLE, title);
        json.put(KEY_UPLOADER, uploader == null ? JSONObject.NULL : uploader);
        json.put(KEY_DURATION, duration);
        json.put(KEY_THUMBNAIL, thumbnailUrl == null ? JSONObject.NULL : thumbnailUrl);
        return json;
    }

    @NonNull
    static DownloadListItem fromJson(@NonNull final JSONObject json) throws JSONException {
        final String itemUrl = json.getString(KEY_URL);
        return new DownloadListItem(
                json.getInt(KEY_SERVICE_ID),
                itemUrl,
                json.optString(KEY_TITLE, itemUrl),
                json.isNull(KEY_UPLOADER) ? null : json.optString(KEY_UPLOADER, null),
                json.optLong(KEY_DURATION, -1),
                json.isNull(KEY_THUMBNAIL) ? null : json.optString(KEY_THUMBNAIL, null));
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DownloadListItem)) {
            return false;
        }
        final DownloadListItem that = (DownloadListItem) o;
        return serviceId == that.serviceId
                && duration == that.duration
                && url.equals(that.url)
                && title.equals(that.title)
                && Objects.equals(uploader, that.uploader)
                && Objects.equals(thumbnailUrl, that.thumbnailUrl);
    }

    @Override
    public int hashCode() {
        return Objects.hash(serviceId, url, title, uploader, duration, thumbnailUrl);
    }
}

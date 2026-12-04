package org.schabi.newpipe.download.list;

import static org.schabi.newpipe.extractor.stream.DeliveryMethod.PROGRESSIVE_HTTP;
import static org.schabi.newpipe.util.ListHelper.getStreamsOfSpecifiedDelivery;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;

import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.VideoStream;
import org.schabi.newpipe.settings.NewPipeSettings;
import org.schabi.newpipe.streams.io.StoredDirectoryHelper;
import org.schabi.newpipe.streams.io.StoredFileHelper;
import org.schabi.newpipe.util.ExtractorHelper;
import org.schabi.newpipe.util.FilenameUtils;
import org.schabi.newpipe.util.ListHelper;
import org.schabi.newpipe.util.SecondaryStreamHelper;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import us.shandian.giga.get.MissionRecoveryInfo;
import us.shandian.giga.postprocessing.Postprocessing;
import us.shandian.giga.service.DownloadManager;
import us.shandian.giga.service.DownloadManagerService;

/**
 * Starts the downloads of many {@link DownloadListItem}s at once, without showing the
 * {@link org.schabi.newpipe.download.DownloadDialog} for each of them.
 * <p>
 * The streams are chosen with the same logic the download dialog uses for its default
 * selection: the preferred (or the requested) resolution and the default video format for
 * videos, the default audio track and format for audio. Video-only streams are muxed with a
 * matching audio stream. The files are saved in the default download folders.
 * </p>
 */
public final class DownloadListBatchDownloader {
    private static final String TAG = "DownloadListBatch";
    private static final String OPUS_SUFFIX = "opus";
    private static final String OGG_MIME = "audio/ogg";
    private static final int DEFAULT_THREADS = 3;

    private DownloadListBatchDownloader() {
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Options and results
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * What should be downloaded for every stream of the list.
     */
    public static final class Option {
        private final boolean audioOnly;
        @Nullable
        private final String resolution;
        @Nullable
        private final String folderUri;

        private Option(final boolean audioOnly,
                       @Nullable final String resolution,
                       @Nullable final String folderUri) {
            this.audioOnly = audioOnly;
            this.resolution = resolution;
            this.folderUri = folderUri;
        }

        /**
         * @param resolution the resolution to look for (e.g. {@code 720p} or the value of
         *                   {@link R.string#best_resolution_key}), or {@code null} to use the
         *                   default resolution set in the video &amp; audio settings
         * @return an option to download videos (with audio)
         */
        @NonNull
        public static Option video(@Nullable final String resolution) {
            return new Option(false, resolution, null);
        }

        /**
         * @return an option to download only the audio of every stream
         */
        @NonNull
        public static Option audio() {
            return new Option(true, null, null);
        }

        /**
         * @param folder the folder all files of the batch are saved in, instead of the default
         *               download folders
         * @return a copy of this option which saves the files in the given folder
         */
        @NonNull
        public Option withFolder(@NonNull final Uri folder) {
            return new Option(audioOnly, resolution, folder.toString());
        }

        public boolean isAudioOnly() {
            return audioOnly;
        }

        @Nullable
        public String getResolution() {
            return resolution;
        }
    }

    public enum Status {
        /** The download has been handed to the download manager. */
        STARTED,
        /** A file with the same name already exists in the download folder. */
        ALREADY_EXISTS,
        /** Something went wrong, see {@link Result#getError()}. */
        FAILED
    }

    /**
     * The outcome of the attempt to start the download of a single item.
     */
    public static final class Result {
        @NonNull
        private final DownloadListItem item;
        @NonNull
        private final Status status;
        @Nullable
        private final Throwable error;

        Result(@NonNull final DownloadListItem item,
               @NonNull final Status status,
               @Nullable final Throwable error) {
            this.item = item;
            this.status = status;
            this.error = error;
        }

        @NonNull
        public DownloadListItem getItem() {
            return item;
        }

        @NonNull
        public Status getStatus() {
            return status;
        }

        @Nullable
        public Throwable getError() {
            return error;
        }
    }

    /**
     * Thrown when a file with the target name already exists, so that a stream which has already
     * been downloaded (or is being downloaded) is not downloaded twice.
     */
    static final class AlreadyExistsException extends IOException {
        AlreadyExistsException(final String filename) {
            super("File already exists: " + filename);
        }
    }

    /**
     * Thrown when no downloadable stream could be found.
     */
    static final class NoStreamsException extends IOException {
        NoStreamsException(final String streamUrl) {
            super("No downloadable streams available for " + streamUrl);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Storage
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * Loads the default download folder the same way the download service does, and checks
     * whether it can be used right away (the same checks the download dialog performs before
     * asking the user to pick a folder).
     *
     * @param context any context
     * @param audio   {@code true} for the audio folder, {@code false} for the video folder
     * @return the folder, or {@code null} if it is not set or can't be used
     */
    @Nullable
    public static StoredDirectoryHelper getUsableStorage(@NonNull final Context context,
                                                         final boolean audio) {
        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        final String path = prefs.getString(context.getString(audio
                ? R.string.download_path_audio_key
                : R.string.download_path_video_key), null);
        if (path == null || path.isEmpty() || path.charAt(0) == File.separatorChar) {
            return null; // not set, or old path style which the service resets anyway
        }

        final StoredDirectoryHelper storage;
        try {
            storage = new StoredDirectoryHelper(context, Uri.parse(path),
                    audio ? DownloadManager.TAG_AUDIO : DownloadManager.TAG_VIDEO);
        } catch (final Exception e) {
            Log.w(TAG, "Could not load the download folder " + path, e);
            return null;
        }

        if (storage.isDirect() == NewPipeSettings.useStorageAccessFramework(context)
                || storage.isInvalidSafStorage()) {
            return null;
        }
        return storage;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Batch download
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * Starts the downloads of the given items one after the other. Network requests and file
     * creation happen on a background thread; the returned observable emits its results on the
     * main thread, one for every item, and never errors.
     *
     * @param context any context (the application context is used)
     * @param items   the items to download
     * @param option  what to download for every item
     * @return an observable emitting one {@link Result} per item
     */
    @NonNull
    public static Observable<Result> downloadAll(@NonNull final Context context,
                                                 @NonNull final List<DownloadListItem> items,
                                                 @NonNull final Option option) {
        final Context appContext = context.getApplicationContext();
        return Observable.fromIterable(new ArrayList<>(items))
                .concatMapSingle(item -> downloadSingle(appContext, item, option));
    }

    @NonNull
    private static Single<Result> downloadSingle(@NonNull final Context context,
                                                 @NonNull final DownloadListItem item,
                                                 @NonNull final Option option) {
        return Single.defer(() -> ExtractorHelper.getStreamInfo(
                        item.getServiceId(), item.getUrl(), false))
                .subscribeOn(Schedulers.io())
                .map(info -> prepare(context, info, option))
                .observeOn(AndroidSchedulers.mainThread())
                .map(prepared -> {
                    prepared.start(context);
                    return new Result(item, Status.STARTED, null);
                })
                .onErrorReturn(throwable -> {
                    if (throwable instanceof AlreadyExistsException) {
                        return new Result(item, Status.ALREADY_EXISTS, throwable);
                    }
                    Log.w(TAG, "Could not start the download of " + item.getUrl(), throwable);
                    return new Result(item, Status.FAILED, throwable);
                });
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Stream selection (runs on a background thread)
    //////////////////////////////////////////////////////////////////////////*/

    @NonNull
    static PreparedDownload prepare(@NonNull final Context context,
                                    @NonNull final StreamInfo info,
                                    @NonNull final Option option) throws IOException {
        // audio tracks: pick the default track (e.g. the original language) like the dialog does
        final List<AudioStream> audioStreams =
                getStreamsOfSpecifiedDelivery(info.getAudioStreams(), PROGRESSIVE_HTTP);
        final List<List<AudioStream>> groupedAudioStreams =
                ListHelper.getGroupedAudioStreams(context, audioStreams);
        final int trackIndex = ListHelper.getDefaultAudioTrackGroup(context, groupedAudioStreams);
        final List<AudioStream> trackStreams =
                trackIndex >= 0 && trackIndex < groupedAudioStreams.size()
                        ? groupedAudioStreams.get(trackIndex)
                        : audioStreams;

        if (!option.isAudioOnly()) {
            final VideoStream videoStream = selectVideoStream(context, info, option,
                    trackStreams, groupedAudioStreams.size() > 1);
            if (videoStream != null) {
                return prepareVideo(context, info, videoStream, trackStreams,
                        getStorage(context, option, false));
            }
            // e.g. SoundCloud or Bandcamp: there is no video, so download the audio instead
        }
        return prepareAudio(context, info, trackStreams, getStorage(context, option, true));
    }

    /**
     * @param context any context
     * @param option  the batch option, possibly with a folder chosen for this batch
     * @param audio   whether an audio file is going to be saved
     * @return the folder chosen for the batch, or else the default download folder (for audio,
     * the video folder is used if no audio folder is set)
     * @throws IOException if no usable folder is available
     */
    @NonNull
    private static StoredDirectoryHelper getStorage(@NonNull final Context context,
                                                    @NonNull final Option option,
                                                    final boolean audio) throws IOException {
        if (option.folderUri != null) {
            return new StoredDirectoryHelper(context, Uri.parse(option.folderUri),
                    audio ? DownloadManager.TAG_AUDIO : DownloadManager.TAG_VIDEO);
        }

        StoredDirectoryHelper storage = getUsableStorage(context, audio);
        if (storage == null && audio) {
            storage = getUsableStorage(context, false);
        }
        if (storage == null) {
            throw new IOException("The download folder is not set");
        }
        return storage;
    }

    @Nullable
    private static VideoStream selectVideoStream(@NonNull final Context context,
                                                 @NonNull final StreamInfo info,
                                                 @NonNull final Option option,
                                                 @NonNull final List<AudioStream> trackStreams,
                                                 final boolean multipleAudioTracks) {
        // TODO: Adapt this code when the downloader supports other types of stream deliveries
        final List<VideoStream> videoStreams = ListHelper.getSortedStreamVideosList(
                context,
                getStreamsOfSpecifiedDelivery(info.getVideoStreams(), PROGRESSIVE_HTTP),
                getStreamsOfSpecifiedDelivery(info.getVideoOnlyStreams(), PROGRESSIVE_HTTP),
                false,
                // if there are multiple languages, prefer video-only streams so that the
                // default audio track can be muxed in
                multipleAudioTracks);

        // avoid silent videos: skip video-only streams without a matching audio stream
        final List<VideoStream> candidates = new ArrayList<>(videoStreams.size());
        for (final VideoStream stream : videoStreams) {
            if (!stream.isVideoOnly()
                    || SecondaryStreamHelper.getAudioStreamFor(context, trackStreams, stream)
                    != null) {
                candidates.add(stream);
            }
        }
        final List<VideoStream> usable = candidates.isEmpty() ? videoStreams : candidates;
        if (usable.isEmpty()) {
            return null;
        }

        final int index = option.resolution == null
                ? ListHelper.getDefaultResolutionIndex(context, usable)
                : ListHelper.getResolutionIndex(context, usable, option.resolution);
        return usable.get(Math.max(0, Math.min(index, usable.size() - 1)));
    }

    @NonNull
    private static PreparedDownload prepareVideo(@NonNull final Context context,
                                                 @NonNull final StreamInfo info,
                                                 @NonNull final VideoStream videoStream,
                                                 @NonNull final List<AudioStream> trackStreams,
                                                 @NonNull final StoredDirectoryHelper storage)
            throws IOException {
        AudioStream secondaryStream = null;
        String psName = null;
        if (videoStream.isVideoOnly()) {
            secondaryStream =
                    SecondaryStreamHelper.getAudioStreamFor(context, trackStreams, videoStream);
            if (secondaryStream != null) {
                psName = videoStream.getFormat() == MediaFormat.MPEG_4
                        ? Postprocessing.ALGORITHM_MP4_FROM_DASH_MUXER
                        : Postprocessing.ALGORITHM_WEBM_MUXER;
            }
        }

        final MediaFormat format = videoStream.getFormat();
        final StoredFileHelper file = createTargetFile(context, storage, info,
                format == null ? null : format.getSuffix(),
                format == null ? null : format.mimeType);

        final String[] urls;
        final ArrayList<MissionRecoveryInfo> recoveryInfo = new ArrayList<>(2);
        recoveryInfo.add(new MissionRecoveryInfo(videoStream));
        if (secondaryStream == null) {
            urls = new String[]{videoStream.getContent()};
        } else {
            urls = new String[]{videoStream.getContent(), secondaryStream.getContent()};
            recoveryInfo.add(new MissionRecoveryInfo(secondaryStream));
        }

        return new PreparedDownload(info, urls, file, 'v', psName, recoveryInfo);
    }

    @NonNull
    private static PreparedDownload prepareAudio(@NonNull final Context context,
                                                 @NonNull final StreamInfo info,
                                                 @NonNull final List<AudioStream> trackStreams,
                                                 @NonNull final StoredDirectoryHelper storage)
            throws IOException {
        if (trackStreams.isEmpty()) {
            throw new NoStreamsException(info.getUrl());
        }
        final int index = ListHelper.getDefaultAudioFormat(context, trackStreams);
        final AudioStream audioStream =
                trackStreams.get(Math.max(0, Math.min(index, trackStreams.size() - 1)));

        final MediaFormat format = audioStream.getFormat();
        String psName = null;
        final String suffix;
        final String mime;
        if (format == MediaFormat.WEBMA_OPUS) {
            psName = Postprocessing.ALGORITHM_OGG_FROM_WEBM_DEMUXER;
            suffix = OPUS_SUFFIX;
            mime = OGG_MIME;
        } else {
            if (format == MediaFormat.M4A) {
                psName = Postprocessing.ALGORITHM_M4A_NO_DASH;
            }
            suffix = format == null ? null : format.getSuffix();
            mime = format == null ? null : format.mimeType;
        }

        final StoredFileHelper file = createTargetFile(context, storage, info, suffix, mime);
        final ArrayList<MissionRecoveryInfo> recoveryInfo = new ArrayList<>(1);
        recoveryInfo.add(new MissionRecoveryInfo(audioStream));
        return new PreparedDownload(info, new String[]{audioStream.getContent()}, file, 'a',
                psName, recoveryInfo);
    }

    @NonNull
    private static StoredFileHelper createTargetFile(@NonNull final Context context,
                                                     @NonNull final StoredDirectoryHelper storage,
                                                     @NonNull final StreamInfo info,
                                                     @Nullable final String suffix,
                                                     @Nullable final String mime)
            throws IOException {
        final String baseName = FilenameUtils.createFilename(context, info.getName());
        final String filename = suffix == null ? baseName : baseName + "." + suffix;
        final String fileMime = mime == null ? StoredFileHelper.DEFAULT_MIME : mime;

        if (!storage.mkdirs()) {
            throw new IOException("Could not create the download folder");
        }
        if (storage.findFile(filename) != null) {
            // either already downloaded or currently being downloaded
            throw new AlreadyExistsException(filename);
        }
        final StoredFileHelper file = storage.createFile(filename, fileMime);
        if (file == null || !file.canWrite()) {
            throw new IOException("Could not create the file " + filename);
        }
        return file;
    }

    /**
     * Everything {@link DownloadManagerService#startMission} needs to start a download.
     */
    static final class PreparedDownload {
        private final StreamInfo info;
        private final String[] urls;
        private final StoredFileHelper storage;
        private final char kind;
        @Nullable
        private final String psName;
        private final ArrayList<MissionRecoveryInfo> recoveryInfo;

        PreparedDownload(final StreamInfo info,
                         final String[] urls,
                         final StoredFileHelper storage,
                         final char kind,
                         @Nullable final String psName,
                         final ArrayList<MissionRecoveryInfo> recoveryInfo) {
            this.info = info;
            this.urls = urls;
            this.storage = storage;
            this.kind = kind;
            this.psName = psName;
            this.recoveryInfo = recoveryInfo;
        }

        void start(@NonNull final Context context) {
            final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            final int threads = prefs.getInt(context.getString(R.string.default_download_threads),
                    DEFAULT_THREADS);
            DownloadManagerService.startMission(context, urls, storage, kind, threads, info,
                    psName, null, 0, recoveryInfo);
        }
    }
}

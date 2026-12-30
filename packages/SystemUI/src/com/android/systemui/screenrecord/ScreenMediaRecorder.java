/*
 * Copyright (C) 2020 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.screenrecord;

import static android.content.Context.MEDIA_PROJECTION_SERVICE;

import static com.android.systemui.screenrecord.ScreenRecordingAudioSource.INTERNAL;
import static com.android.systemui.screenrecord.ScreenRecordingAudioSource.MIC;
import static com.android.systemui.screenrecord.ScreenRecordingAudioSource.MIC_AND_INTERNAL;

import android.annotation.Nullable;
import android.app.ActivityManager;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.display.VirtualDisplayConfig;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaRecorder;
import android.media.ThumbnailUtils;
import android.media.projection.IMediaProjection;
import android.media.projection.IMediaProjectionManager;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.media.projection.StopReason;
import android.net.Uri;
import android.os.Handler;
import android.os.Environment;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.provider.MediaStore;
import android.text.format.DateUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.Size;
import android.view.Display;
import android.view.Surface;

import androidx.annotation.NonNull;

import com.android.internal.R;
import com.android.systemui.mediaprojection.MediaProjectionCaptureTarget;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Recording screen and mic/internal audio
 */
public class ScreenMediaRecorder {
    private static final int TOTAL_NUM_TRACKS = 1;
    private static final int VIDEO_FRAME_RATE = 30;
    private static final int VIDEO_FRAME_RATE_TO_RESOLUTION_RATIO = 6;
    private static final int LOW_VIDEO_FRAME_RATE_TO_RESOLUTION_RATIO = 2;
    private static final int LOW_VIDEO_FRAME_RATE = 25;
    private static final int AUDIO_BIT_RATE = 196000;
    private static final int AUDIO_SAMPLE_RATE = 44100;
    private static final int MAX_DURATION_MS = (int) DateUtils.HOUR_IN_MILLIS;
    private static final long MAX_FILESIZE_BYTES = 5000000000L;
    private static final long MAX_FILESIZE_BYTES_LONGER = 16106100000L; // 15 GiB
    private static final String TAG = "ScreenMediaRecorder";

    private File mTempVideoFile;
    private File mTempAudioFile;
    private MediaProjection mMediaProjection;
    private Surface mInputSurface;
    private VirtualDisplay mVirtualDisplay;
    private MediaRecorder mMediaRecorder;
    private int mUid;
    private ScreenInternalAudioRecorder mAudio;
    private ScreenRecordingAudioSource mAudioSource;
    private Long mStartTimeMillis = 0L;
    private final MediaProjectionCaptureTarget mCaptureRegion;
    private final Handler mHandler;
    private final int mDisplayId;
    private final AtomicBoolean mIsStarted = new AtomicBoolean();
    private int mMaxRefreshRate;
    private String mAvcProfileLevel;

    private boolean mLowQuality;
    private boolean mLongerDuration;
    private boolean mHEVC;
    private int mResolutionMode;
    private int mRequestedFps;
    private int mTimeLimitMs;
    private long mFileSizeBytes;
    private float mBitrateMultiplier = 1.0f;

    private Context mContext;
    ScreenMediaRecorderListener mListener;

    public ScreenMediaRecorder(
            Context context,
            Handler handler,
            int uid,
            ScreenRecordingAudioSource audioSource,
            MediaProjectionCaptureTarget captureRegion,
            int displayId,
            ScreenMediaRecorderListener listener) {
        this(context, handler, uid, audioSource, captureRegion,
                displayId, listener, false, false, false);
    }

    public ScreenMediaRecorder(
            Context context,
            Handler handler,
            int uid,
            ScreenRecordingAudioSource audioSource,
            MediaProjectionCaptureTarget captureRegion,
            int displayId,
            ScreenMediaRecorderListener listener,
            boolean lowQuality,
            boolean longerDuration,
            boolean hevc) {
        mContext = context;
        mHandler = handler;
        mUid = uid;
        mCaptureRegion = captureRegion;
        mListener = listener;
        mAudioSource = audioSource;
        mDisplayId = displayId;
        mLowQuality = lowQuality;
        mLongerDuration = longerDuration;
        mHEVC = hevc;
        mMaxRefreshRate = mContext.getResources().getInteger(
                com.android.systemui.res.R.integer.config_screenRecorderMaxFramerate);
        mAvcProfileLevel = mContext.getResources().getString(
                com.android.systemui.res.R.string.config_screenRecorderAVCProfileLevel);
    }

    public void setLowQuality(boolean low) {
        mLowQuality = low;
    }

    public void setLongerDuration(boolean longer) {
        mLongerDuration = longer;
    }

    public void setHEVC(boolean hevc) {
        mHEVC = hevc;
    }

    public void setResolutionMode(int resolutionMode) {
        mResolutionMode = resolutionMode;
    }

    public void setRequestedFps(int fps) {
        mRequestedFps = fps;
    }

    public void setTimeLimitMs(int timeLimitMs) {
        mTimeLimitMs = timeLimitMs;
    }

    public void setFileSizeBytes(long fileSizeBytes) {
        mFileSizeBytes = fileSizeBytes;
    }

    public void setBitrateMultiplier(float multiplier) {
        mBitrateMultiplier = multiplier;
    }

    private void prepare() throws IOException, RemoteException, RuntimeException {
        //Setup media projection
        IBinder b = ServiceManager.getService(MEDIA_PROJECTION_SERVICE);
        IMediaProjectionManager mediaService =
                IMediaProjectionManager.Stub.asInterface(b);
        IMediaProjection proj =
                mediaService.createProjection(
                        mUid,
                        mContext.getPackageName(),
                        MediaProjectionManager.TYPE_SCREEN_CAPTURE,
                        false,
                        mDisplayId);
        IMediaProjection projection = IMediaProjection.Stub.asInterface(proj.asBinder());
        if (mCaptureRegion != null) {
            projection.setLaunchCookie(mCaptureRegion.getLaunchCookie());
            projection.setTaskId(mCaptureRegion.getTaskId());
        }
        final MediaProjectionCallback mediaProjectionCallback = new MediaProjectionCallback(
                mListener, mContext.getUserId());
        mMediaProjection = new MediaProjection(mContext, projection);
        mMediaProjection.registerCallback(mediaProjectionCallback, mHandler);

        File cacheDir = mContext.getCacheDir();
        cacheDir.mkdirs();
        mTempVideoFile = File.createTempFile("temp", ".mp4", cacheDir);

        // Set up media recorder
        mMediaRecorder = new MediaRecorder(mContext);

        // Set up audio source
        if (mAudioSource == MIC) {
            mMediaRecorder.setAudioSource(MediaRecorder.AudioSource.DEFAULT);
        }
        mMediaRecorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);

        mMediaRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);


        // Set up video
        DisplayMetrics metrics = new DisplayMetrics();
        DisplayManager dm = mContext.getSystemService(DisplayManager.class);
        Display display = dm.getDisplay(mDisplayId);
        display.getRealMetrics(metrics);
        int refreshRate;
        if (mRequestedFps > 0) {
            refreshRate = mRequestedFps;
        } else {
            refreshRate = mLowQuality
                    ? LOW_VIDEO_FRAME_RATE
                    : Math.round(display.getRefreshRate());
        }
        if (mMaxRefreshRate != 0 && refreshRate > mMaxRefreshRate) refreshRate = mMaxRefreshRate;
        int targetWidth = metrics.widthPixels;
        int targetHeight = metrics.heightPixels;
        if (mResolutionMode > 0) {
            int longEdge = Math.max(targetWidth, targetHeight);
            if (longEdge > mResolutionMode) {
                double scale = (double) mResolutionMode / longEdge;
                targetWidth = (int) (targetWidth * scale);
                targetHeight = (int) (targetHeight * scale);
            }
        } else if (mResolutionMode == -1) {
            targetWidth = targetWidth * 3 / 4;
            targetHeight = targetHeight * 3 / 4;
        }
        VideoParameters videoParameters = getSupportedSize(targetWidth,
                targetHeight, refreshRate);
        int resRatio = mLowQuality ? LOW_VIDEO_FRAME_RATE_TO_RESOLUTION_RATIO
                : VIDEO_FRAME_RATE_TO_RESOLUTION_RATIO;
        int vidBitRate = (int) Math.min(
                (long) ((double) videoParameters.bitrate(resRatio) * mBitrateMultiplier),
                Integer.MAX_VALUE);
        long maxFilesize = mFileSizeBytes > 0 ? mFileSizeBytes
                : (mLongerDuration ? MAX_FILESIZE_BYTES_LONGER : MAX_FILESIZE_BYTES);
        if (!mHEVC) {
            int defaultLevel = mLowQuality ? MediaCodecInfo.CodecProfileLevel.AVCLevel32
                    : getAvcProfileLevelCodeByName(mAvcProfileLevel);
            int profile = MediaCodecInfo.CodecProfileLevel.AVCProfileMain;
            int level = selectAvcLevel(
                    videoParameters.mWidth, videoParameters.mHeight,
                    videoParameters.mRefreshRate, vidBitRate,
                    defaultLevel, profile, videoParameters.mProfileLevels);
            mMediaRecorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            mMediaRecorder.setVideoEncodingProfileLevel(profile, level);
        } else {
            int defaultLevel = mLowQuality ? MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel31
                    : MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel41;
            int profile = MediaCodecInfo.CodecProfileLevel.HEVCProfileMain;
            int level = selectHevcHighTierLevel(
                    videoParameters.mWidth, videoParameters.mHeight,
                    videoParameters.mRefreshRate, vidBitRate,
                    defaultLevel, profile, videoParameters.mProfileLevels);
            mMediaRecorder.setVideoEncoder(MediaRecorder.VideoEncoder.HEVC);
            mMediaRecorder.setVideoEncodingProfileLevel(profile, level);
        }
        mMediaRecorder.setVideoSize(videoParameters.mWidth, videoParameters.mHeight);
        mMediaRecorder.setVideoFrameRate(videoParameters.mRefreshRate);
        mMediaRecorder.setVideoEncodingBitRate(vidBitRate);
        int maxDurationMs = mTimeLimitMs > 0 ? mTimeLimitMs : (mLongerDuration ? 0 : MAX_DURATION_MS);
        mMediaRecorder.setMaxDuration(maxDurationMs);
        mMediaRecorder.setMaxFileSize(maxFilesize);

        // Set up audio
        if (mAudioSource == MIC) {
            mMediaRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.HE_AAC);
            mMediaRecorder.setAudioChannels(TOTAL_NUM_TRACKS);
            mMediaRecorder.setAudioEncodingBitRate(AUDIO_BIT_RATE);
            mMediaRecorder.setAudioSamplingRate(AUDIO_SAMPLE_RATE);
        }

        mMediaRecorder.setOutputFile(mTempVideoFile);
        mMediaRecorder.prepare();
        // Create surface
        mInputSurface = mMediaRecorder.getSurface();
        // Defer attaching mInputSurface until after mMediaRecorder.start() so the initial
        // mirrored frame is not dropped by skip-frames-before on a static screen.
        VirtualDisplayConfig.Builder virtualDisplayConfig =
                new VirtualDisplayConfig.Builder(
                                "Recording Display",
                                videoParameters.mWidth,
                                videoParameters.mHeight,
                                metrics.densityDpi)
                        .setFlags(DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR)
                        .setDisplayIdToMirror(mDisplayId)
                        .setRequestedRefreshRate(videoParameters.mRefreshRate);
        mVirtualDisplay = mMediaProjection.createVirtualDisplay(
                virtualDisplayConfig,
                new VirtualDisplay.Callback() {
                    @Override
                    public void onStopped() {
                        mediaProjectionCallback.onStop();
                    }
                },
                mHandler);

        mMediaRecorder.setOnInfoListener((mr, what, extra) -> mListener.onInfo(mr, what, extra));
        if (mAudioSource == INTERNAL ||
                mAudioSource == MIC_AND_INTERNAL) {
            mTempAudioFile = File.createTempFile("temp", ".aac",
                    mContext.getCacheDir());
            mAudio = new ScreenInternalAudioRecorder(mTempAudioFile.getAbsolutePath(),
                    mMediaProjection, mAudioSource == MIC_AND_INTERNAL);
        }

    }

    /**
     * Match human-readable AVC level name to its constant value.
     */
    private int getAvcProfileLevelCodeByName(final String levelName) {
        switch (levelName) {
            case "3": return MediaCodecInfo.CodecProfileLevel.AVCLevel3;
            case "3.1": return MediaCodecInfo.CodecProfileLevel.AVCLevel31;
            case "3.2": return MediaCodecInfo.CodecProfileLevel.AVCLevel32;
            case "4": return MediaCodecInfo.CodecProfileLevel.AVCLevel4;
            case "4.1": return MediaCodecInfo.CodecProfileLevel.AVCLevel41;
            default:
            case "4.2": return MediaCodecInfo.CodecProfileLevel.AVCLevel42;
        }
    }

    private int selectAvcLevel(int width, int height, int frameRate, int bitRate,
            int defaultLevel, int profile, MediaCodecInfo.CodecProfileLevel[] profileLevels) {
        long fs = (long) ((width + 15) / 16) * ((height + 15) / 16);
        long mbps = fs * frameRate;
        int[] levels = {
                MediaCodecInfo.CodecProfileLevel.AVCLevel3,
                MediaCodecInfo.CodecProfileLevel.AVCLevel31,
                MediaCodecInfo.CodecProfileLevel.AVCLevel32,
                MediaCodecInfo.CodecProfileLevel.AVCLevel4,
                MediaCodecInfo.CodecProfileLevel.AVCLevel41,
                MediaCodecInfo.CodecProfileLevel.AVCLevel42,
                MediaCodecInfo.CodecProfileLevel.AVCLevel5,
                MediaCodecInfo.CodecProfileLevel.AVCLevel51,
                MediaCodecInfo.CodecProfileLevel.AVCLevel52,
                MediaCodecInfo.CodecProfileLevel.AVCLevel6,
                MediaCodecInfo.CodecProfileLevel.AVCLevel61,
                MediaCodecInfo.CodecProfileLevel.AVCLevel62,
        };
        long[] maxFs = {
                1620, 3600, 5120, 8192, 8192, 8704,
                22080, 36864, 36864, 139264, 139264, 139264,
        };
        long[] maxMbps = {
                40500, 108000, 216000, 245760, 245760, 522240,
                589824, 983040, 2073600, 4177920, 8355840, 16711680,
        };
        long[] maxBr = {
                10_000_000L, 14_000_000L, 20_000_000L, 20_000_000L,
                50_000_000L, 50_000_000L, 135_000_000L, 240_000_000L,
                240_000_000L, 240_000_000L, 480_000_000L, 800_000_000L,
        };
        return selectSupportedLevel(
                levels, maxFs, maxMbps, maxBr, fs, mbps, bitRate,
                defaultLevel, profile, /* tierMask= */ 0, profileLevels);
    }

    private static final int HEVC_HIGH_TIER_LEVELS =
            MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel1
                    | MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel2
                    | MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel21
                    | MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel3
                    | MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel31
                    | MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel4
                    | MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel41
                    | MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel5
                    | MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel51
                    | MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel52
                    | MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel6
                    | MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel61
                    | MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel62;

    private int selectHevcHighTierLevel(int width, int height, int frameRate, int bitRate,
            int defaultLevel, int profile, MediaCodecInfo.CodecProfileLevel[] profileLevels) {
        long fs = (long) width * height;
        long sampleRate = fs * frameRate;
        int[] levels = {
                MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel31,
                MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel4,
                MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel41,
                MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel5,
                MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel51,
                MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel52,
                MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel6,
                MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel61,
                MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel62,
        };
        long[] maxFs = {
                983040L, 2228224L, 2228224L,
                8912896L, 8912896L, 8912896L,
                35651584L, 35651584L, 35651584L,
        };
        long[] maxSampleRate = {
                33_177_600L, 66_846_720L, 133_693_440L,
                267_386_880L, 534_773_760L, 1_069_547_520L,
                1_069_547_520L, 2_139_095_040L, 4_278_190_080L,
        };
        long[] maxBr = {
                10_000_000L, 30_000_000L, 50_000_000L,
                100_000_000L, 160_000_000L, 240_000_000L,
                240_000_000L, 480_000_000L, 800_000_000L,
        };
        return selectSupportedLevel(
                levels, maxFs, maxSampleRate, maxBr, fs, sampleRate, bitRate,
                defaultLevel, profile, HEVC_HIGH_TIER_LEVELS, profileLevels);
    }

    private static int selectSupportedLevel(int[] levels, long[] maxFs, long[] maxRate,
            long[] maxBr, long fs, long rate, int bitRate, int defaultLevel, int profile,
            int tierMask, MediaCodecInfo.CodecProfileLevel[] profileLevels) {
        boolean foundProfile = false;
        int maxSupported = 0;
        if (profileLevels != null) {
            for (MediaCodecInfo.CodecProfileLevel pl : profileLevels) {
                if (pl.profile != profile) {
                    continue;
                }
                foundProfile = true;
                if (tierMask != 0 && (pl.level & tierMask) == 0) {
                    continue;
                }
                if (pl.level > maxSupported) {
                    maxSupported = pl.level;
                }
            }
        }
        int selected = defaultLevel;
        if (foundProfile && maxSupported == 0) {
            return selected;
        }
        for (int i = 0; i < levels.length; i++) {
            int candidate = levels[i];
            if (candidate < defaultLevel) {
                continue;
            }
            if (maxSupported > 0 && candidate > maxSupported) {
                break;
            }
            selected = candidate;
            if (fs <= maxFs[i] && rate <= maxRate[i] && bitRate <= maxBr[i]) {
                return candidate;
            }
        }
        return selected;
    }

    /**
     * Find the highest supported screen resolution and refresh rate for the given dimensions on
     * this device, up to actual size and given rate.
     * If possible this will return the same values as given, but values may be smaller on some
     * devices.
     *
     * @param screenWidth  Actual pixel width of screen
     * @param screenHeight Actual pixel height of screen
     * @param refreshRate  Desired refresh rate
     * @return returns {@link VideoParameters} for the screen recording.
     */
    private VideoParameters getSupportedSize(final int screenWidth, final int screenHeight,
            int refreshRate)
            throws IOException {
        String videoType = mHEVC ? MediaFormat.MIMETYPE_VIDEO_HEVC : MediaFormat.MIMETYPE_VIDEO_AVC;

        // Get max size from the encoder,
        // implicitly decoder supports this size and
        // ensure recordings will be playable on device
        MediaCodec encoder = MediaCodec.createEncoderByType(videoType);
        MediaCodecInfo.CodecCapabilities codecCapabilities =
                encoder.getCodecInfo().getCapabilitiesForType(videoType);
        MediaCodecInfo.VideoCapabilities vc = codecCapabilities.getVideoCapabilities();
        MediaCodecInfo.CodecProfileLevel[] profileLevels = codecCapabilities.profileLevels;
        encoder.release();

        // Check if we can support screen size as-is
        int width = vc.getSupportedWidths().getUpper();
        int height = vc.getSupportedHeights().getUpper();

        int screenWidthAligned = screenWidth;
        if (screenWidthAligned % vc.getWidthAlignment() != 0) {
            screenWidthAligned -= (screenWidthAligned % vc.getWidthAlignment());
        }
        int screenHeightAligned = screenHeight;
        if (screenHeightAligned % vc.getHeightAlignment() != 0) {
            screenHeightAligned -= (screenHeightAligned % vc.getHeightAlignment());
        }

        if (width >= screenWidthAligned && height >= screenHeightAligned
                && vc.isSizeSupported(screenWidthAligned, screenHeightAligned)) {
            // Desired size is supported, now get the rate
            VideoParameters parameters = adjustSizeForFrameRate(
                    vc,
                    profileLevels,
                    screenWidth,
                    screenHeight,
                    screenWidthAligned,
                    screenHeightAligned,
                    refreshRate);
            Log.d(TAG, "Screen size supported with parameters: " + parameters);
            return parameters;
        }

        // Otherwise, resize for max supported size
        double scale = Math.min(((double) width / screenWidth),
                ((double) height / screenHeight));

        int scaledWidth = (int) (screenWidth * scale);
        int scaledHeight = (int) (screenHeight * scale);
        if (scaledWidth % vc.getWidthAlignment() != 0) {
            scaledWidth -= (scaledWidth % vc.getWidthAlignment());
        }
        if (scaledHeight % vc.getHeightAlignment() != 0) {
            scaledHeight -= (scaledHeight % vc.getHeightAlignment());
        }

        // Find max supported rate for size
        VideoParameters parameters = adjustSizeForFrameRate(
                vc, profileLevels, screenWidth, screenHeight, scaledWidth, scaledHeight,
                refreshRate);
        Log.d(TAG, "Resized by " + scale + " to parameters: " + parameters);
        return parameters;
    }

    private VideoParameters adjustSizeForFrameRate(
            MediaCodecInfo.VideoCapabilities videoCapabilities,
            MediaCodecInfo.CodecProfileLevel[] profileLevels,
            int screenWidth,
            int screenHeight,
            int maxWidth,
            int maxHeight,
            int frameRate) {
        int maxRate = getSupportedFrameRateFor(videoCapabilities, maxWidth, maxHeight);
        if (maxRate >= frameRate || mRequestedFps == 0) {
            return new VideoParameters(
                    /* mWidth= */ maxWidth,
                    /* mHeight= */ maxHeight,
                    /* mRefreshRate= */ Math.min(maxRate, frameRate),
                    /* mProfileLevels= */ profileLevels);
        }

        int widthAlignment = videoCapabilities.getWidthAlignment();
        int heightAlignment = videoCapabilities.getHeightAlignment();
        int minWidth = videoCapabilities.getSupportedWidths().getLower();
        int minHeight = videoCapabilities.getSupportedHeights().getLower();

        for (int height = maxHeight; height >= minHeight; height -= heightAlignment) {
            int width = (int) ((long) screenWidth * height / screenHeight);
            width -= width % widthAlignment;
            if (width > maxWidth) {
                continue;
            }
            if (width < minWidth) {
                break;
            }
            if (videoCapabilities.areSizeAndRateSupported(width, height, frameRate)) {
                Log.d(
                        TAG,
                        "Resized for requested rate " + frameRate + ": " + width + ", " + height);
                return new VideoParameters(
                        /* mWidth= */ width,
                        /* mHeight= */ height,
                        /* mRefreshRate= */ frameRate,
                        /* mProfileLevels= */ profileLevels);
            }
        }
        return new VideoParameters(
                /* mWidth= */ maxWidth,
                /* mHeight= */ maxHeight,
                /* mRefreshRate= */ Math.min(maxRate, frameRate),
                /* mProfileLevels= */ profileLevels);
    }

    /**
     * Start screen recording
     */
    public void start() throws IOException, RemoteException, RuntimeException {
        Log.d(TAG, "start recording");
        prepare();
        mMediaRecorder.start();
        if (mVirtualDisplay != null) {
            mVirtualDisplay.setSurface(mInputSurface);
        }
        mStartTimeMillis = System.currentTimeMillis();
        mListener.onStarted();
        recordInternalAudio();
        mIsStarted.set(true);
    }

    /**
     * End screen recording, throws an exception if stopping recording failed
     */
    public void end(@StopReason int stopReason) throws IOException {
        if (mIsStarted.compareAndSet(true, false)) {
            Closer closer = new Closer();

            // MediaRecorder might throw RuntimeException if stopped immediately after starting
            // We should remove the recording in this case as it will be invalid
            closer.register(mMediaRecorder::stop);
            // Stopping the projection invalidates the playback capture mix.
            closer.register(this::stopInternalAudioRecording);
            closer.register(mMediaRecorder::release);
            closer.register(mInputSurface::release);
            closer.register(mVirtualDisplay::release);
            closer.register(() -> {
                if (stopReason == StopReason.STOP_UNKNOWN) {
                    // Attempt to call MediaProjection#stop() even if it might have already been
                    // called.
                    // If projection has already been stopped, then nothing will happen. Else, stop
                    // will be logged as a manually requested stop from host app.
                    mMediaProjection.stop();
                } else {
                    // In any other case, the stop reason is related to the recorder, so pass it
                    // on here
                    mMediaProjection.stop(stopReason);
                }
            });

            closer.close();

            mMediaRecorder = null;
            mMediaProjection = null;

            Log.d(TAG, "end recording");
        } else {
            Log.d(TAG, "recording hasn't been started. Nothing to end");
        }
    }

    private void stopInternalAudioRecording() {
        if (mAudioSource == INTERNAL || mAudioSource == MIC_AND_INTERNAL) {
            mAudio.end();
            mAudio = null;
        }
    }

    private void recordInternalAudio() throws IllegalStateException {
        if (mAudioSource == INTERNAL || mAudioSource == MIC_AND_INTERNAL) {
            mAudio.start();
        }
    }

    public SavedRecording save() throws IOException, IllegalStateException {
        return save(createRecordingUri());
    }

    public Uri createRecordingUri() {
        String saveDate = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        String fileName = mStartTimeMillis > 0L
                ? String.format("screen-%s-%d.mp4", saveDate, mStartTimeMillis)
                : String.format("screen-%s.mp4", saveDate);

        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName);
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        values.put(MediaStore.Video.Media.DATE_ADDED, System.currentTimeMillis());
        values.put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis());
        values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + File.separator + "ScreenRecords");

        ContentResolver resolver = mContext.getContentResolver();
        Uri collectionUri = MediaStore.Video.Media.getContentUri(
                MediaStore.VOLUME_EXTERNAL_PRIMARY);
        return ContentProvider.maybeAddUserId(resolver.insert(collectionUri, values),
                mContext.getUserId());
    }

    /**
     * Store recorded video
     */
    public SavedRecording save(Uri itemUri)
            throws IOException, IllegalStateException {
        Log.d(TAG, itemUri.toString());
        ContentResolver resolver = mContext.getContentResolver();
        if (mAudioSource == MIC_AND_INTERNAL || mAudioSource == INTERNAL) {
            try {
                Log.d(TAG, "muxing recording");
                File file = File.createTempFile("temp", ".mp4",
                        mContext.getCacheDir());
                ScreenRecordingMuxer muxer = new ScreenRecordingMuxer(
                        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
                        file.getAbsolutePath(),
                        mTempVideoFile.getAbsolutePath(),
                        mTempAudioFile.getAbsolutePath());
                muxer.mux();
                mTempVideoFile.delete();
                mTempVideoFile = file;
            } catch (IOException e) {
                Log.e(TAG, "muxing recording " + e.getMessage());
                e.printStackTrace();
            }
        }

        // Add to the mediastore
        OutputStream os = resolver.openOutputStream(itemUri, "w");
        Files.copy(mTempVideoFile.toPath(), os);
        os.close();
        if (mTempAudioFile != null) mTempAudioFile.delete();
        SavedRecording recording = new SavedRecording(
                itemUri, mTempVideoFile, getRequiredThumbnailSize());
        mTempVideoFile.delete();
        return recording;
    }

    /**
     * Returns the required {@code Size} of the thumbnail.
     */
    private Size getRequiredThumbnailSize() {
        int thumbnailIconHeight = mContext.getResources().getDimensionPixelSize(
                R.dimen.notification_big_picture_max_height);
        int thumbnailIconWidth = mContext.getResources().getDimensionPixelSize(
                R.dimen.notification_big_picture_max_width);
        return new Size(thumbnailIconWidth, thumbnailIconHeight);
    }

    /**
     * Release the resources without saving the data
     */
    public void release() {
        if (mTempVideoFile != null) {
            mTempVideoFile.delete();
        }
        if (mTempAudioFile != null) {
            mTempAudioFile.delete();
        }
    }

    /**
     * Currently, screen recording is being treated as a real time usecase which is at the same
     * priority as any other video encoding/decoding usecases. This can result in video playback and
     * recording failures while screen recording is in progress.
     *
     * Test the selfie enabled when increasing the cap because it's known to overflow the
     * buffer when it is too high.
     *
     * @return frame rate that is supported by the codec and adjusted for the screen recording.
     */
    private int getSupportedFrameRateFor(MediaCodecInfo.VideoCapabilities vc, int width,
            int height) {
        return vc.getSupportedFrameRatesFor(width, height).getUpper().intValue();
    }

    private static final class MediaProjectionCallback extends MediaProjection.Callback {

        private final ScreenMediaRecorderListener mListener;
        private final int mUserId;

        MediaProjectionCallback(ScreenMediaRecorderListener listener, int userId) {
            mListener = listener;
            mUserId = userId;
        }

        @Override
        public void onStop() {
            Log.d(TAG, "Projection stopped");
            mListener.onStopped(mUserId, StopReason.STOP_TARGET_REMOVED);
        }

        @Override
        public void onCapturedContentVisibilityChanged(boolean isVisible) {
            if (!isVisible) {
                Log.d(TAG, "Content became invisible");
                mListener.onStopped(mUserId, StopReason.STOP_TARGET_REMOVED);
            }
        }
    }

    /**
     * Object representing the recording
     */
    public static class SavedRecording {

        @NonNull
        private final Uri mUri;
        @Nullable
        private final Icon mThumbnailIcon;

        public SavedRecording(@NonNull Uri uri, File file, Size thumbnailSize) {
            this(uri, createThumbnail(file, thumbnailSize));
        }

        public SavedRecording(@NonNull Uri uri, @Nullable Icon thumbnailIcon) {
            mUri = uri;
            mThumbnailIcon = thumbnailIcon;
        }

        @NonNull
        public Uri getUri() {
            return mUri;
        }

        public @Nullable Icon getThumbnail() {
            return mThumbnailIcon;
        }

        @Nullable
        private static Icon createThumbnail(File file, Size thumbnailSize) {
            Icon thumbnailIcon = null;
            try {
                Bitmap thumbnailBitmap = ThumbnailUtils.createVideoThumbnail(
                        file, thumbnailSize, null);
                thumbnailIcon = Icon.createWithBitmap(thumbnailBitmap);
            } catch (IOException e) {
                Log.e(TAG, "Error creating thumbnail", e);
            }
            return thumbnailIcon;
        }
    }

    public interface ScreenMediaRecorderListener {

        /**
         * Called when the recording actually starts
         */
        void onStarted();

        /**
         * Called to indicate an info or a warning during recording.
         * See {@link MediaRecorder.OnInfoListener} for the full description.
         */
        void onInfo(MediaRecorder mr, int what, int extra);

        /**
         * Called when the recording stopped by the system.
         * For example, this might happen when doing partial screen sharing of an app
         * and the app that is being captured is closed.
         */
        void onStopped(int userId, @StopReason int stopReason);
    }

    /**
     * Allows to register multiple {@link Closeable} objects and close them all by calling
     * {@link Closer#close}. If there is an exception thrown during closing of one
     * of the registered closeables it will continue trying closing the rest closeables.
     * If there are one or more exceptions thrown they will be re-thrown at the end.
     * In case of multiple exceptions only the first one will be thrown and all the rest
     * will be printed.
     */
    private static class Closer implements Closeable {
        private final List<Closeable> mCloseables = new ArrayList<>();

        void register(Closeable closeable) {
            mCloseables.add(closeable);
        }

        @Override
        public void close() throws IOException {
            Throwable throwable = null;

            for (int i = 0; i < mCloseables.size(); i++) {
                Closeable closeable = mCloseables.get(i);

                try {
                    closeable.close();
                } catch (Throwable e) {
                    if (throwable == null) {
                        throwable = e;
                    } else {
                        e.printStackTrace();
                    }
                }
            }

            if (throwable != null) {
                if (throwable instanceof IOException) {
                    throw (IOException) throwable;
                }

                if (throwable instanceof RuntimeException) {
                    throw (RuntimeException) throwable;
                }

                throw (Error) throwable;
            }
        }
    }

    private record VideoParameters(
            int mWidth,
            int mHeight,
            int mRefreshRate,
            MediaCodecInfo.CodecProfileLevel[] mProfileLevels) {

        int bitrate() {
            return bitrate(VIDEO_FRAME_RATE_TO_RESOLUTION_RATIO);
        }

        int bitrate(int resRatio) {
            long rate = (long) mWidth * mHeight * mRefreshRate / VIDEO_FRAME_RATE * resRatio;
            return (int) Math.min(rate, Integer.MAX_VALUE);
        }
    }
}

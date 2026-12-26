/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.systemui.media.remedia.data.repository

import android.annotation.UserIdInt
import android.app.WallpaperColors
import android.content.Context
import android.content.pm.PackageManager
import android.content.theming.ThemeStyle
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Process
import android.provider.Settings
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.android.internal.annotations.GuardedBy
import com.android.internal.logging.InstanceId
import com.android.systemui.common.shared.model.ContentDescription
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.media.MediaSessionManager
import com.android.systemui.media.NotificationMediaManager
import com.android.systemui.media.controls.data.model.MediaSortKeyModel
import com.android.systemui.media.controls.shared.model.MediaData
import com.android.systemui.media.controls.util.MediaControllerFactory
import com.android.systemui.media.remedia.data.model.MediaControllerDataModel
import com.android.systemui.media.remedia.data.model.MediaDataModel
import com.android.systemui.media.remedia.data.model.UpdateArtInfoModel
import com.android.systemui.media.remedia.shared.model.MediaColorScheme
import com.android.systemui.media.remedia.shared.model.MediaSessionState
import com.android.systemui.monet.ColorScheme
import com.android.systemui.res.R
import com.android.systemui.settings.UserTracker
import com.android.systemui.statusbar.notification.collection.provider.OnReorderingAllowedListener
import com.android.systemui.statusbar.notification.collection.provider.VisualStabilityProvider
import com.android.systemui.util.Utils
import com.android.systemui.util.settings.SecureSettings
import com.android.systemui.util.time.SystemClock
import java.util.TreeMap
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A repository that holds the state of current media on the device. */
interface MediaRepository {
    /** Current sorted media sessions. */
    val currentMedia: List<MediaDataModel>

    val keysNeedRemoval: List<InstanceId>

    /** Index of the current visible media session */
    val currentCarouselIndex: Int

    /** Whether media carousel should show first media session. */
    val shouldScrollToFirst: Boolean

    val isSwipedAway: Boolean

    val isUserInitiatedRemovalQueued: Boolean

    /** Whether guts state should show on carousel. */
    val isGutsVisible: Boolean

    val allowMediaOnLockscreen: Boolean

    val visualStabilityListenerFlow: Flow<Unit>

    val isReorderingAllowed: Boolean

    /** Seek to [to], in milliseconds on the media session with the given [sessionKey]. */
    fun seek(sessionKey: InstanceId, to: Long)

    /** Reorders media list when media is not visible to user */
    fun reorderMedia()

    fun storeCarouselIndex(index: Int)

    /** Resets [shouldScrollToFirst] flag. */
    fun resetScrollToFirst()

    fun storeIsGutsVisible(isGutsVisible: Boolean)

    fun setSwipedAwayState()

    fun cleanKeysNeedRemoval()
}

@SysUISingleton
class MediaRepositoryImpl
@VisibleForTesting
internal constructor(
    @Application private val applicationContext: Context,
    @Application private val applicationScope: CoroutineScope,
    @Background val backgroundDispatcher: CoroutineDispatcher,
    private val visualStabilityProvider: VisualStabilityProvider,
    private val systemClock: SystemClock,
    private val secureSettings: SecureSettings,
    private val mediaControllerFactory: MediaControllerFactory,
    private val mediaSessionManager: MediaSessionManager = MediaSessionManager.get(),
    userTracker: UserTracker? = null,
) :
    MediaRepository,
    MediaPipelineRepository(
        applicationContext,
        applicationScope,
        backgroundDispatcher,
        secureSettings,
        userTracker,
    ) {

    @Inject
    constructor(
        @Application applicationContext: Context,
        @Application applicationScope: CoroutineScope,
        @Background backgroundDispatcher: CoroutineDispatcher,
        visualStabilityProvider: VisualStabilityProvider,
        systemClock: SystemClock,
        secureSettings: SecureSettings,
        mediaControllerFactory: MediaControllerFactory,
        userTracker: UserTracker,
    ) : this(
        applicationContext,
        applicationScope,
        backgroundDispatcher,
        visualStabilityProvider,
        systemClock,
        secureSettings,
        mediaControllerFactory,
        MediaSessionManager.get(),
        userTracker,
    )

    override val currentMedia: SnapshotStateList<MediaDataModel> = mutableStateListOf()

    override var currentCarouselIndex by mutableIntStateOf(0)

    override var shouldScrollToFirst by mutableStateOf(false)

    override var isGutsVisible by mutableStateOf(false)

    override val keysNeedRemoval: SnapshotStateList<InstanceId> = mutableStateListOf()

    override var isSwipedAway by mutableStateOf(false)
    override var isUserInitiatedRemovalQueued by mutableStateOf(false)

    @GuardedBy("mediaMutex")
    private var sortedMedia = TreeMap<MediaSortKeyModel, MediaDataModel>(comparator)
    private val modelSources = mutableMapOf<InstanceId, MediaData>()
    private val nativeArtworkOwners = mutableSetOf<InstanceId>()

    // To store active controllers and their callbacks
    private val activeControllerModels = mutableMapOf<InstanceId, MediaControllerDataModel>()
    // To store active polling jobs
    private val positionPollers = mutableMapOf<InstanceId, Job>()
    private val mediaMutex = Mutex()

    private var _allowMediaOnLockscreen by mutableStateOf(super.allowMediaPlayerOnLockscreen.value)

    override val allowMediaOnLockscreen: Boolean
        get() = _allowMediaOnLockscreen

    init {
        applicationScope.launch {
            super.allowMediaPlayerOnLockscreen.collect { _allowMediaOnLockscreen = it }
        }
    }

    override val visualStabilityListenerFlow: Flow<Unit> = callbackFlow {
        val listener = OnReorderingAllowedListener { trySend(Unit) }
        visualStabilityProvider.addPersistentReorderingAllowedListener(listener)
        awaitClose { visualStabilityProvider.removeReorderingAllowedListener(listener) }
    }

    override val isReorderingAllowed: Boolean
        get() = visualStabilityProvider.isReorderingAllowed

    @GuardedBy("mediaMutex") private var hasPublishedLockscreenArtwork = false

    @GuardedBy("mediaMutex") private var publishedLockscreenArtworkInstanceId: InstanceId? = null

    @GuardedBy("mediaMutex") private var publishedLockscreenArtworkSource: Drawable? = null

    @GuardedBy("mediaMutex") private var publishedMediaColor: Int? = null

    @GuardedBy("mediaMutex")
    private var publishedArtworkSource: MediaSessionManager.ArtworkSource? = null

    override fun addCurrentUserMediaEntry(data: MediaData): UpdateArtInfoModel? {
        return super.addCurrentUserMediaEntry(data).also {
            applicationScope.launch {
                mediaMutex.withLock {
                    addToSortedMediaLocked(data)
                    if (data.canBeRemoved() && !useMediaResumption(applicationContext)) {
                        if (!visualStabilityProvider.isReorderingAllowed) {
                            isUserInitiatedRemovalQueued = isSwipedAway
                            keysNeedRemoval.add(data.instanceId)
                        }
                    } else {
                        keysNeedRemoval.remove(data.instanceId)
                    }
                    isSwipedAway = false
                }
            }
        }
    }

    override fun removeCurrentUserMediaEntry(key: InstanceId): MediaData? {
        return super.removeCurrentUserMediaEntry(key)?.also {
            applicationScope.launch {
                mediaMutex.withLock {
                    if (!mutableUserEntries.value.containsKey(it.instanceId))
                        removeFromSortedMediaLocked(it)
                    publishLockscreenArtworkLocked()
                }
            }
        }
    }

    override fun removeCurrentUserMediaEntry(key: InstanceId, data: MediaData): Boolean {
        return super.removeCurrentUserMediaEntry(key, data).also {
            if (it) {
                applicationScope.launch {
                    mediaMutex.withLock {
                        if (!mutableUserEntries.value.containsKey(data.instanceId))
                            removeFromSortedMediaLocked(data)
                        publishLockscreenArtworkLocked()
                    }
                }
            }
        }
    }

    override fun clearCurrentUserMedia() {
        val userEntries = LinkedHashMap<InstanceId, MediaData>(mutableUserEntries.value)
        mutableUserEntries.value = LinkedHashMap()
        applicationScope.launch {
            mediaMutex.withLock {
                userEntries.forEach {
                    if (!mutableUserEntries.value.containsKey(it.key))
                        removeFromSortedMediaLocked(it.value)
                }
                publishLockscreenArtworkLocked()
            }
        }
    }

    override fun seek(sessionKey: InstanceId, to: Long) {
        activeControllerModels[sessionKey]?.controller?.let { controller ->
            controller.transportControls.seekTo(to)
            applicationScope.launch {
                mediaMutex.withLock {
                    currentMedia
                        .find { it.instanceId == sessionKey }
                        ?.let { latestModel ->
                            updateMediaModelInStateLocked(latestModel) { it.copy(positionMs = to) }
                        }
                }
            }
        }
    }

    override fun reorderMedia() {
        applicationScope.launch {
            mediaMutex.withLock {
                currentMedia.clear()
                currentMedia.addAll(sortedMedia.values.toList())
            }
        }
        currentCarouselIndex = 0
        isGutsVisible = false
        isUserInitiatedRemovalQueued = false
    }

    override fun storeCarouselIndex(index: Int) {
        currentCarouselIndex = index
    }

    override fun resetScrollToFirst() {
        shouldScrollToFirst = false
    }

    override fun storeIsGutsVisible(isGutsVisible: Boolean) {
        this.isGutsVisible = isGutsVisible
    }

    override fun setSwipedAwayState() {
        isSwipedAway = true
    }

    override fun cleanKeysNeedRemoval() {
        keysNeedRemoval.clear()
    }

    private fun MediaData.canBeRemoved(): Boolean {
        return isPlaying?.let { !it } ?: isClearable && !active
    }

    @GuardedBy("mediaMutex")
    private suspend fun addToSortedMediaLocked(data: MediaData) {
        val sortedMap = TreeMap<MediaSortKeyModel, MediaDataModel>(comparator)
        val currentModel = sortedMedia.values.find { it.instanceId == data.instanceId }

        sortedMap.putAll(sortedMedia.filter { (_, model) -> model.instanceId != data.instanceId })

        mutableUserEntries.value[data.instanceId]
            ?.takeIf { it === data }
            ?.let { mediaData ->
                with(mediaData) {
                    val updateModel =
                        modelSources[instanceId]?.let { getUpdateInfoModel(it, mediaData) }
                    val sortKey =
                        MediaSortKeyModel(
                            isPlaying,
                            playbackLocation,
                            active,
                            resumption,
                            lastActive,
                            notificationKey,
                            systemClock.currentTimeMillis(),
                            instanceId,
                        )
                    val useCurrentController = currentModel != null && currentModel.token == token
                    val controller =
                        if (useCurrentController) {
                            activeControllerModels[currentModel?.instanceId]?.controller
                        } else {
                            withContext(backgroundDispatcher) {
                                token?.let { mediaControllerFactory.create(applicationContext, it) }
                            }
                        }
                    val (icon, background, nativeArtwork) =
                        getIconAndBackground(mediaData, currentModel, updateModel, controller)
                    val cachedColorScheme =
                        currentModel
                            ?.takeIf {
                                it.background === background && it.packageName == packageName
                            }
                            ?.colorScheme
                    val mediaModel = toDataModel(controller, icon, background, cachedColorScheme)
                    if (mutableUserEntries.value[instanceId] !== mediaData) return@let
                    modelSources[instanceId] = mediaData
                    if (nativeArtwork) nativeArtworkOwners.add(instanceId)
                    else nativeArtworkOwners.remove(instanceId)
                    sortedMap[sortKey] = mediaModel

                    // Only setup controller when needed a new one.
                    if (!useCurrentController) {
                        controller?.let { setupControllerLocked(mediaModel.instanceId, it) }
                    }

                    var isNewToCurrentMedia = true
                    val currentList = mutableListOf<MediaDataModel>().apply { addAll(currentMedia) }
                    currentList.forEachIndexed { index, mediaDataModel ->
                        if (mediaDataModel.instanceId == data.instanceId) {
                            isNewToCurrentMedia = false
                            if (mediaDataModel != mediaModel) {
                                currentList[index] = mediaModel
                            }
                        }
                    }
                    currentMedia.clear()
                    if (isNewToCurrentMedia && active) {
                        shouldScrollToFirst = true
                        currentMedia.addAll(sortedMap.values.toList())
                    } else {
                        currentMedia.addAll(currentList)
                    }

                    sortedMedia = sortedMap
                    publishLockscreenArtworkLocked()
                }
            }
    }

    @GuardedBy("mediaMutex")
    private fun removeFromSortedMediaLocked(data: MediaData) {
        val selectedId = currentMedia.getOrNull(currentCarouselIndex)?.instanceId
        currentMedia.removeIf { model -> data.instanceId == model.instanceId }
        modelSources.remove(data.instanceId)
        nativeArtworkOwners.remove(data.instanceId)
        val selectedIndex = currentMedia.indexOfFirst { it.instanceId == selectedId }
        currentCarouselIndex =
            if (selectedIndex >= 0) selectedIndex
            else currentCarouselIndex.coerceIn(0, currentMedia.lastIndex.coerceAtLeast(0))
        sortedMedia =
            TreeMap<MediaSortKeyModel, MediaDataModel>(comparator).apply {
                putAll(sortedMedia.filter { (_, model) -> model.instanceId != data.instanceId })
            }
        clearControllerStateLocked(data.instanceId)
    }

    /**
     * Keeps artwork and album-art color listeners in sync with the highest-priority active session.
     */
    @GuardedBy("mediaMutex")
    private suspend fun publishLockscreenArtworkLocked() {

        // The carousel can keep its visual order while playback priority changes.
        val activeModel =
            sortedMedia.values.firstOrNull {
                it.isActive && mutableUserEntries.value[it.instanceId]?.active == true
            }
        val sourceData = activeModel?.let { mutableUserEntries.value[it.instanceId] }
        if (activeModel != null && modelSources[activeModel.instanceId] !== sourceData) return
        val sourceDrawable = (activeModel?.background as? Icon.Loaded)?.drawable
        val mediaColor = activeModel?.colorScheme?.primary?.toArgb()
        val artworkSource =
            activeModel?.let { model ->
                val metadata = activeControllerModels[model.instanceId]?.controller?.metadata
                val uris =
                    ART_URI_KEYS.mapNotNull { key ->
                            metadata?.getString(key)?.takeIf { it.isNotBlank() }
                        }
                        .distinct()
                MediaSessionManager.ArtworkSource(
                    title = model.title,
                    artist = model.subtitle,
                    album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty(),
                    uris = uris,
                    userId = sourceData?.userId ?: -1,
                    appUid = sourceData?.appUid ?: Process.INVALID_UID,
                    packageName = sourceData?.packageName ?: model.packageName,
                )
            }
        val artworkChanged =
            !hasPublishedLockscreenArtwork ||
                publishedLockscreenArtworkInstanceId != activeModel?.instanceId ||
                publishedLockscreenArtworkSource !== sourceDrawable
        val colorChanged = !hasPublishedLockscreenArtwork || publishedMediaColor != mediaColor
        val sourceChanged =
            !hasPublishedLockscreenArtwork || publishedArtworkSource != artworkSource
        if (!artworkChanged && !colorChanged && !sourceChanged) {
            return
        }

        val lockscreenDrawable =
            if (artworkChanged) sourceDrawable?.copyForLockscreen(sourceData?.artwork) else null
        // A session can be removed or replaced while its bitmap is copied off the main thread.
        // Its queued repository update will publish the new artwork (or clear it) instead.
        if (
            activeModel != null &&
                (mutableUserEntries.value[activeModel.instanceId] !== sourceData ||
                    sourceData?.active != true)
        ) {
            return
        }
        hasPublishedLockscreenArtwork = true
        publishedLockscreenArtworkInstanceId = activeModel?.instanceId
        publishedLockscreenArtworkSource = sourceDrawable
        publishedMediaColor = mediaColor
        publishedArtworkSource = artworkSource
        if (sourceChanged) {
            mediaSessionManager.onArtworkSourceChanged(artworkSource)
        }
        if (artworkChanged) {
            mediaSessionManager.onAlbumArtChanged(lockscreenDrawable)
        }
        // Pulse, clock styles and Now Playing also need colors when the legacy panel is absent.
        if (artworkChanged || colorChanged) {
            mediaColor?.let { mediaSessionManager.onMediaColorsChanged(it) }
        }
    }

    /** Returns an independent drawable so lockscreen processing cannot mutate Compose state. */
    private suspend fun Drawable.copyForLockscreen(
        sourceIcon: android.graphics.drawable.Icon?
    ): Drawable? =
        withContext(backgroundDispatcher) {
            try {
                if (this@copyForLockscreen is BitmapDrawable) {
                    // newDrawable().mutate() alone still shares the Bitmap, which lockscreen
                    // effects can recycle. Keep the Compose bitmap independent as well.
                    bitmap
                        ?.takeUnless { it.isRecycled }
                        ?.copy(Bitmap.Config.ARGB_8888, false)
                        ?.let { BitmapDrawable(applicationContext.resources, it) }
                } else {
                    // Reload only if this drawable cannot create an independent ConstantState.
                    (constantState?.newDrawable(applicationContext.resources)
                            ?: sourceIcon?.loadDrawable(applicationContext))
                        ?.takeUnless { it === this@copyForLockscreen }
                        ?.mutate()
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Cannot copy lockscreen media artwork", e)
                null
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "Not enough memory to copy lockscreen media artwork", e)
                null
            }
        }

    private suspend fun MediaData.toDataModel(
        controller: MediaController?,
        icon: Icon,
        background: Icon?,
        cachedColorScheme: MediaColorScheme?,
    ): MediaDataModel {
        return withContext(backgroundDispatcher) {
            val metadata = controller?.metadata
            val currentPlaybackState = controller?.playbackState

            val duration =
                (metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L).coerceAtLeast(0L)
            val position =
                currentPlaybackState?.computeActualPosition(duration)?.coerceIn(0L, duration) ?: 0L
            val state = currentPlaybackState?.state ?: PlaybackState.STATE_NONE
            MediaDataModel(
                instanceId = instanceId,
                appUid = appUid,
                packageName = packageName,
                appName = app.toString(),
                appIcon = icon,
                background = background,
                title =
                    metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.takeIf {
                        it.isNotBlank()
                    }
                        ?: metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf {
                            it.isNotBlank()
                        }
                        ?: song?.toString().orEmpty(),
                subtitle =
                    metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf {
                        it.isNotBlank()
                    }
                        ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)?.takeIf {
                            it.isNotBlank()
                        }
                        ?: artist?.toString().orEmpty(),
                colorScheme =
                    cachedColorScheme
                        ?: getScheme(
                            artwork,
                            packageName,
                            userId,
                            (background as? Icon.Loaded)?.drawable,
                        ),
                notificationActions = actions,
                notificationActionsCompressed = actionsToShowInCompact,
                playbackStateActions = semanticActions,
                outputDevice = device,
                clickIntent = clickIntent,
                state =
                    when {
                        NotificationMediaManager.isPlayingState(state) -> MediaSessionState.Playing
                        NotificationMediaManager.isConnectingState(state) ->
                            MediaSessionState.Buffering
                        else -> MediaSessionState.Paused
                    },
                durationMs = duration,
                positionMs = position,
                canShowSeekbar = canShowSeekbar(currentPlaybackState, metadata),
                canBeScrubbed = isSeekAvailable(currentPlaybackState),
                canBeDismissed = isClearable,
                isActive = active,
                isResume = resumption,
                resumeAction = resumeAction,
                isExplicit = isExplicit,
                suggestionData = suggestionData,
                token = token,
                needsImmediateRemoval =
                    canBeRemoved() &&
                        !useMediaResumption(applicationContext) &&
                        visualStabilityProvider.isReorderingAllowed,
            )
        }
    }

    private suspend fun getIconAndBackground(
        currentData: MediaData,
        currentModel: MediaDataModel?,
        updateModel: UpdateArtInfoModel?,
        controller: MediaController?,
    ): Triple<Icon, Icon?, Boolean> {
        return withContext(backgroundDispatcher) {
            with(currentData) {
                val icon =
                    if (currentModel != null && updateModel?.isAppIconUpdated == false) {
                        currentModel.appIcon
                    } else {
                        appIcon?.loadDrawable(applicationContext)?.let { drawable ->
                            Icon.Loaded(
                                drawable,
                                contentDescription = ContentDescription.Loaded(app),
                            )
                        } ?: getAltIcon(packageName, currentData.userId)
                    }
                val metadata = controller?.metadata
                val nativeArtwork =
                    (metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON))
                        ?.takeUnless { it.isRecycled }
                val oldBitmap =
                    ((currentModel?.background as? Icon.Loaded)?.drawable as? BitmapDrawable)
                        ?.bitmap
                val sameArtwork =
                    nativeArtwork != null &&
                        oldBitmap != null &&
                        !oldBitmap.isRecycled &&
                        (nativeArtwork === oldBitmap || nativeArtwork.sameAs(oldBitmap))
                val background =
                    if (sameArtwork) {
                        currentModel?.background
                    } else if (nativeArtwork != null) {
                        Icon.Loaded(
                            BitmapDrawable(applicationContext.resources, nativeArtwork),
                            null,
                        )
                    } else if (
                        currentModel != null &&
                            updateModel?.isBackgroundUpdated == false &&
                            instanceId !in nativeArtworkOwners
                    ) {
                        currentModel.background
                    } else {
                        artwork?.loadDrawable(applicationContext)?.let { drawable ->
                            Icon.Loaded(drawable, contentDescription = null)
                        }
                    }
                Triple(icon, background, nativeArtwork != null)
            }
        }
    }

    private suspend fun getScheme(
        artwork: android.graphics.drawable.Icon?,
        packageName: String,
        @UserIdInt userId: Int,
        drawable: Drawable? = null,
    ): MediaColorScheme? {
        val wallpaperColors =
            if (drawable == null)
                getWallpaperColor(applicationContext, backgroundDispatcher, artwork)
            else
                try {
                    WallpaperColors.fromDrawable(drawable)
                } catch (_: RuntimeException) {
                    null
                }
        val colorScheme =
            wallpaperColors?.let { ColorScheme(it, false, ThemeStyle.CONTENT) }
                ?: let {
                    val launcherIcon = getAltIcon(packageName, userId)
                    if (launcherIcon is Icon.Loaded) {
                        getColorScheme(launcherIcon.drawable)
                    } else {
                        null
                    }
                }
        return colorScheme?.run {
            MediaColorScheme(
                Color(colorScheme.materialScheme.getPrimaryFixed()),
                Color(colorScheme.materialScheme.getOnPrimaryFixed()),
                Color(colorScheme.materialScheme.getOnSurface()),
            )
        }
    }

    private suspend fun getAltIcon(packageName: String, @UserIdInt userId: Int): Icon {
        return withContext(backgroundDispatcher) {
            try {
                val appInfo =
                    applicationContext.packageManager.getApplicationInfoAsUser(
                        packageName,
                        0,
                        userId,
                    )
                val icon = applicationContext.packageManager.getApplicationIcon(appInfo)
                Icon.Loaded(icon, null)
            } catch (exception: PackageManager.NameNotFoundException) {
                Log.w(TAG, "Cannot find icon for package $packageName", exception)
                Icon.Resource(R.drawable.ic_music_note, null)
            }
        }
    }

    /**
     * This method should be called from a background thread. WallpaperColors.fromBitmap is a
     * blocking call.
     */
    private suspend fun getWallpaperColor(
        applicationContext: Context,
        backgroundDispatcher: CoroutineDispatcher,
        artworkIcon: android.graphics.drawable.Icon?,
    ): WallpaperColors? {
        return withContext(backgroundDispatcher) {
            artworkIcon?.let {
                if (
                    it.type == android.graphics.drawable.Icon.TYPE_BITMAP ||
                        it.type == android.graphics.drawable.Icon.TYPE_ADAPTIVE_BITMAP
                ) {
                    // Avoids extra processing if this is already a valid bitmap
                    it.bitmap.let { artworkBitmap ->
                        if (artworkBitmap.isRecycled) {
                            Log.d(TAG, "Cannot load wallpaper color from a recycled bitmap")
                            null
                        } else {
                            WallpaperColors.fromBitmap(artworkBitmap)
                        }
                    }
                } else {
                    it.loadDrawable(applicationContext)?.let { artworkDrawable ->
                        WallpaperColors.fromDrawable(artworkDrawable)
                    }
                }
            }
        }
    }

    /** Returns [ColorScheme] of media app given its [icon]. */
    private fun getColorScheme(icon: Drawable): ColorScheme? {
        return try {
            ColorScheme(WallpaperColors.fromDrawable(icon), false, ThemeStyle.CONTENT)
        } catch (e: PackageManager.NameNotFoundException) {
            Log.w(TAG, "Fail to get media app info", e)
            null
        }
    }

    @GuardedBy("mediaMutex")
    private fun setupControllerLocked(instanceId: InstanceId, controller: MediaController) {
        // Clear controller state if changed for the same media session.
        clearControllerStateLocked(instanceId)
        val callback =
            object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    applicationScope.launch {
                        mediaMutex.withLock {
                            if (activeControllerModels[instanceId]?.controller !== controller) {
                                return@withLock
                            }
                            updatePlaybackStateLocked(instanceId, state)
                            if (state == null) {
                                clearControllerStateLocked(instanceId)
                            } else {
                                updatePollingState(instanceId, state)
                            }
                        }
                    }
                }

                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    applicationScope.launch {
                        mediaMutex.withLock {
                            if (activeControllerModels[instanceId]?.controller !== controller) {
                                return@withLock
                            }
                            currentMedia
                                .find { it.instanceId == instanceId }
                                ?.let { latestModel ->
                                    val data =
                                        mutableUserEntries.value[instanceId]
                                            ?: return@withLock
                                    val updateModel =
                                        modelSources[data.instanceId]?.let {
                                            getUpdateInfoModel(it, data)
                                        }
                                    val (icon, background, nativeArtwork) =
                                        getIconAndBackground(
                                            data,
                                            latestModel,
                                            updateModel,
                                            controller,
                                        )
                                    val cachedColors =
                                        latestModel.colorScheme.takeIf {
                                            latestModel.background === background
                                        }
                                    val refreshed =
                                        data.toDataModel(controller, icon, background, cachedColors)
                                    if (
                                        activeControllerModels[data.instanceId]?.controller ===
                                            controller &&
                                            mutableUserEntries.value[data.instanceId] === data
                                    ) {
                                        if (nativeArtwork) nativeArtworkOwners.add(data.instanceId)
                                        else nativeArtworkOwners.remove(data.instanceId)
                                        updateMediaModelInStateLocked(latestModel) { refreshed }
                                        publishLockscreenArtworkLocked()
                                    }
                                }
                        }
                    }
                }

                override fun onSessionDestroyed() {
                    applicationScope.launch {
                        mediaMutex.withLock { clearControllerStateLocked(instanceId) }
                    }
                }
            }
        activeControllerModels[instanceId] = MediaControllerDataModel(controller, callback)
        controller.registerCallback(callback)

        // Initial polling setup.
        controller.playbackState?.let { updatePollingState(instanceId, it, requireUpdate = false) }
    }

    private fun updatePollingState(
        instanceId: InstanceId,
        playbackState: PlaybackState,
        requireUpdate: Boolean = true,
    ) {
        val controller = activeControllerModels[instanceId]?.controller ?: return
        val isInMotion = NotificationMediaManager.isPlayingState(playbackState.state)

        if (isInMotion) {
            if (positionPollers[instanceId]?.isActive != true) {
                // Cancel previous if any.
                positionPollers[instanceId]?.cancel()
                positionPollers[instanceId] =
                    applicationScope.launch(backgroundDispatcher) {
                        while (isActive) {
                            val currentController = activeControllerModels[instanceId]?.controller
                            val latestPlaybackState = currentController?.playbackState
                            checkPlaybackPosition(instanceId, latestPlaybackState)
                            delay(POSITION_UPDATE_INTERVAL_MILLIS)
                        }
                        positionPollers.remove(instanceId)
                    }
            }
        } else if (requireUpdate) {
            positionPollers[instanceId]?.cancel()
            positionPollers.remove(instanceId)
            checkPlaybackPosition(instanceId, controller.playbackState)
        }
    }

    private fun PlaybackState.computeActualPosition(mediaDurationMs: Long): Long {
        var currentPosition = position
        if (NotificationMediaManager.isPlayingState(state)) {
            val currentTime = systemClock.elapsedRealtime()
            if (lastPositionUpdateTime > 0) {
                var estimatedPosition =
                    (playbackSpeed * (currentTime - lastPositionUpdateTime)).toLong() + position
                if (mediaDurationMs in 0..<estimatedPosition) {
                    estimatedPosition = mediaDurationMs
                } else if (estimatedPosition < 0) {
                    estimatedPosition = 0
                }
                currentPosition = estimatedPosition
            }
        }
        return currentPosition
    }

    private fun checkPlaybackPosition(instanceId: InstanceId, playbackState: PlaybackState?) {
        applicationScope.launch {
            mediaMutex.withLock {
                if (!activeControllerModels.containsKey(instanceId)) return@withLock
                updatePlaybackStateLocked(instanceId, playbackState)
            }
        }
    }

    @GuardedBy("mediaMutex")
    private fun updatePlaybackStateLocked(instanceId: InstanceId, playbackState: PlaybackState?) {
        val controller = activeControllerModels[instanceId]?.controller
        currentMedia
            .find { it.instanceId == instanceId }
            ?.let { latestModel ->
                val newPosition = playbackState?.computeActualPosition(latestModel.durationMs)
                updateMediaModelInStateLocked(latestModel) {
                    it.copy(
                        positionMs = newPosition?.coerceIn(0L, it.durationMs) ?: it.positionMs,
                        state =
                            when {
                                playbackState != null &&
                                    NotificationMediaManager.isPlayingState(playbackState.state) ->
                                    MediaSessionState.Playing
                                playbackState != null &&
                                    NotificationMediaManager.isConnectingState(
                                        playbackState.state
                                    ) -> MediaSessionState.Buffering
                                else -> MediaSessionState.Paused
                            },
                        canShowSeekbar = canShowSeekbar(playbackState, controller?.metadata),
                        canBeScrubbed = isSeekAvailable(playbackState),
                    )
                }
            }
    }

    private fun clearControllerStateLocked(instanceId: InstanceId) {
        positionPollers[instanceId]?.cancel()
        positionPollers.remove(instanceId)
        activeControllerModels[instanceId]?.let { it.controller.unregisterCallback(it.callback) }
        activeControllerModels.remove(instanceId)

        currentMedia
            .find { it.instanceId == instanceId }
            ?.let { latestModel ->
                updateMediaModelInStateLocked(latestModel) { model ->
                    model.copy(canBeScrubbed = false, canShowSeekbar = false)
                }
            }
    }

    @GuardedBy("mediaMutex")
    private fun updateMediaModelInStateLocked(
        oldModel: MediaDataModel,
        updateBlock: (MediaDataModel) -> MediaDataModel,
    ) {
        val newModel = updateBlock(oldModel)
        val index = currentMedia.indexOf(oldModel)
        if (index == -1) {
            Log.w(TAG, "Could not find model to update ${oldModel.appName}")
        } else if (oldModel != newModel) {
            sortedMedia.keys
                .find { it.instanceId == newModel.instanceId }
                ?.let {
                    val sortedMap = TreeMap<MediaSortKeyModel, MediaDataModel>(comparator)
                    sortedMap.putAll(
                        sortedMedia.filter { (_, model) -> model.instanceId != newModel.instanceId }
                    )
                    sortedMap[it] = newModel
                    sortedMedia = sortedMap
                }
            currentMedia[index] = newModel
        }
    }

    private fun canShowSeekbar(playbackState: PlaybackState?, metadata: MediaMetadata?): Boolean {
        val duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val state = playbackState?.state ?: PlaybackState.STATE_NONE
        return duration > 0L && state != PlaybackState.STATE_NONE
    }

    private fun isSeekAvailable(playbackState: PlaybackState?): Boolean {
        val state = playbackState?.state ?: PlaybackState.STATE_NONE
        val actions = playbackState?.actions ?: 0L
        return state != PlaybackState.STATE_NONE && (actions and PlaybackState.ACTION_SEEK_TO != 0L)
    }

    private fun useMediaResumption(context: Context): Boolean {
        return Utils.useQsMediaPlayer(context) &&
            secureSettings.getInt(Settings.Secure.MEDIA_CONTROLS_RESUME, 1) > 0
    }

    companion object {
        private const val TAG = "MediaRepository"
        private const val POSITION_UPDATE_INTERVAL_MILLIS = 500L
        private val ART_URI_KEYS =
            arrayOf(
                MediaMetadata.METADATA_KEY_ALBUM_ART_URI,
                MediaMetadata.METADATA_KEY_ART_URI,
                MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI,
            )
    }
}

package com.eddyizm.tempus.service

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.eddyizm.tempus.repository.AutomotiveRepository
import com.eddyizm.tempus.repository.QueueRepository
import com.eddyizm.tempus.util.Constants
import com.eddyizm.tempus.util.ConstantsAA
import com.eddyizm.tempus.util.MappingUtil
import com.eddyizm.tempus.util.Preferences
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "MediaLibrarySessionCallback"
private val queueSourceCache = ConcurrentHashMap<String, List<MediaItem>>()

@UnstableApi
class MediaLibrarySessionCallback(
    context: Context,
    service: BaseMediaService,
    private val automotiveRepository: AutomotiveRepository
) : BaseSessionCallback(context, service) {
    init {
        MediaBrowserTree.initialize(context, automotiveRepository)
    }

    // ─────────────────────────────────────────────────────────────
    // Android Auto — browse
    // ─────────────────────────────────────────────────────────────

    override fun onGetLibraryRoot(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<MediaItem>> {
        Log.d(TAG, "onGetLibraryRoot Start pkg=${browser.packageName}")
        MediaBrowserTree.buildTree()
        return Futures.immediateFuture(LibraryResult.ofItem(MediaBrowserTree.getRootItem(), params))
    }

    override fun onGetChildren(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val future = MediaBrowserTree.getChildren(parentId)

        Log.d(TAG, "onGetChildren parentId = $parentId")

        return Futures.transform(future, { result ->
            val items = (result.value ?: emptyList()).filterNot { isPlaylistAction(it) }
            queueSourceCache[ConstantsAA.QUEUE_CACHED_SOURCE] = items
            cachedSourcePlaylist = playlistOfNode(parentId)
            result
        }, MoreExecutors.directExecutor())
    }

    // ─────────────────────────────────────────────────────────────
    // Android Auto — queue resolution
    // ─────────────────────────────────────────────────────────────

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        Log.d(TAG, "onSetMediaItems")
        val firstItem = mediaItems.firstOrNull()
            ?: return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)

        Log.d(TAG, "mediaId = ${firstItem.mediaId}, startIndex = $startIndex, startPositionMs = $startPositionMs")

        if (isRadio(firstItem)) {
            QueueSource.set(null)
            QueueRepository().deleteAll()
            return super.onSetMediaItems(mediaSession, controller, mediaItems, 0, 0)
        }

        if (isPlaylistAction(firstItem)) {
            val shuffle = firstItem.mediaId.startsWith(ConstantsAA.SHUFFLE_ALL_PREFIX)
            mediaSession.player.shuffleModeEnabled = shuffle
            Preferences.setShuffleModeEnabled(shuffle)
            return Futures.transform(playlistActionItems(firstItem), { items ->
                if (items.isEmpty()) throw NoSuchElementException("Empty playlist")
                saveQueue(items)
                QueueSource.set(sourcePlaylistOf(firstItem))
                val start = if (shuffle) items.indices.random() else 0
                MediaSession.MediaItemsWithStartPosition(items, start, 0)
            }, MoreExecutors.directExecutor())
        }

        val voiceQuery = voiceQueryOf(firstItem)
        if (voiceQuery != null) {
            return Futures.transform(
                resolveVoiceQuery(voiceQuery),
                { resolved ->
                    saveQueue(resolved.mediaItems)
                    QueueSource.set(null)
                    resolved
                },
                MoreExecutors.directExecutor()
            )
        }

        val source = sourcePlaylistOf(firstItem)
        val futureQueue = resolveQueueForItem(firstItem, mediaItems)

        return Futures.transform(
            futureQueue,
            { resolvedItems ->
                if (!resolvedItems.isNullOrEmpty()) saveQueue(resolvedItems)
                QueueSource.set(source)
                MediaSession.MediaItemsWithStartPosition(
                    resolvedItems ?: emptyList(),
                    startIndex,
                    startPositionMs
                )
            },
            MoreExecutors.directExecutor()
        )
    }

    // Drift: playlist behind the songs in queueSourceCache, null when they are not a playlist's
    private var cachedSourcePlaylist: String? = null

    /** Id of the playlist a browse node shows ("pl:" = a playlist kept on the phone), or null. */
    private fun playlistOfNode(nodeId: String): String? = when {
        nodeId.startsWith(DriftAuto.LIST_PREFIX + "pl:") -> nodeId.removePrefix(DriftAuto.LIST_PREFIX + "pl:")
        nodeId.startsWith(ConstantsAA.PLAYLIST_ID) -> nodeId.removePrefix(ConstantsAA.PLAYLIST_ID).ifEmpty { null }
        else -> null
    }

    /** The playlist a new queue starts from: tagged by the app, or picked in Android Auto. */
    private fun sourcePlaylistOf(item: MediaItem): String? {
        QueueSource.of(item)?.let { return it }
        if (isPlaylistAction(item)) {
            val id = item.mediaId.removePrefix(ConstantsAA.PLAY_ALL_PREFIX).removePrefix(ConstantsAA.SHUFFLE_ALL_PREFIX)
            return if (DriftAuto.isPlaylistNode(id)) playlistOfNode(id) else id
        }
        val parentId = (item.requestMetadata.extras ?: item.mediaMetadata.extras)?.getString("parent_id")
        return if (parentId?.startsWith(ConstantsAA.QUEUE_CACHED_SOURCE) == true) cachedSourcePlaylist else null
    }

    private fun saveQueue(items: List<MediaItem>) {
        val children = items.map { detagForQueue(it) }.mapNotNull { MappingUtil.mapToChild(it) }
        if (children.isNotEmpty()) QueueRepository().insertAll(children, true, 0)
    }

    private fun detagForQueue(item: MediaItem): MediaItem {
        val extras = item.mediaMetadata.extras?.let { Bundle(it) } ?: Bundle()
        extras.remove("parent_id")
        return item.buildUpon()
            .setMediaMetadata(
                item.mediaMetadata.buildUpon()
                    .setExtras(extras)
                    .build()
            )
            .build()
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>
    ): ListenableFuture<List<MediaItem>> {
        Log.d(TAG, "onAddMediaItems")
        val firstItem = mediaItems.firstOrNull() ?: return Futures.immediateFuture(mediaItems)

        Log.d(TAG, "mediaId = ${firstItem.mediaId}")
        val extras = firstItem.requestMetadata.extras ?: firstItem.mediaMetadata.extras
        Log.d(TAG, "extras: ${extras?.keySet()?.joinToString { key -> "$key=${extras.getString(key)}" } ?: "null"}")

        if (isRadio(firstItem)) {
            Log.d(TAG, "Radio")
            return fetchRadioItem(firstItem)
        }

        if (isPlaylistAction(firstItem)) return playlistActionItems(firstItem)

        val voiceQuery = voiceQueryOf(firstItem)
        if (voiceQuery != null) {
            return Futures.transform(
                resolveVoiceQuery(voiceQuery),
                { it.mediaItems },
                MoreExecutors.directExecutor()
            )
        }

        return resolveQueueForItem(firstItem, mediaItems)
    }

    // Drift: an Undertow mix / playlist started directly also counts as "Play"
    private fun isPlaylistAction(item: MediaItem) =
        item.mediaId.startsWith(ConstantsAA.PLAY_ALL_PREFIX) || item.mediaId.startsWith(ConstantsAA.SHUFFLE_ALL_PREFIX) ||
            DriftAuto.isPlaylistNode(item.mediaId)

    /** Songs of the playlist behind a "Play"/"Shuffle" item. */
    private fun playlistActionItems(item: MediaItem): ListenableFuture<List<MediaItem>> {
        val playlistId = item.mediaId.removePrefix(ConstantsAA.PLAY_ALL_PREFIX).removePrefix(ConstantsAA.SHUFFLE_ALL_PREFIX)
        if (DriftAuto.isPlaylistNode(playlistId)) {
            return Futures.transform(DriftAuto.trackItems(playlistId, automotiveRepository),
                { items -> items.map { detagForQueue(it) } }, MoreExecutors.directExecutor())
        }
        return Futures.transform(automotiveRepository.getPlaylistSongs(playlistId), { result ->
            (result?.value ?: emptyList()).map { detagForQueue(it) }
        }, MoreExecutors.directExecutor())
    }

    private fun isRadio(item: MediaItem): Boolean {
        return item.mediaId.startsWith("ir-") ||
                item.mediaMetadata.extras?.getString("type", "") == Constants.MEDIA_TYPE_RADIO ||
                item.requestMetadata.extras?.getString("type", "") == Constants.MEDIA_TYPE_RADIO
    }

    private fun fetchRadioItem(firstItem: MediaItem): ListenableFuture<List<MediaItem>> {
        val radioFuture = Futures.transformAsync(
            automotiveRepository.internetRadioStations,
            { result ->
                val selected = result?.value?.find { it.mediaId == firstItem.mediaId }
                if (selected != null) {
                    val updated = selected.buildUpon()
                        .setMimeType(selected.localConfiguration?.mimeType)
                        .build()
                    Futures.immediateFuture(listOf(updated))
                } else {
                    Futures.immediateFuture(listOf(firstItem))
                }
            },
            androidx.core.content.ContextCompat.getMainExecutor(context)
        )
        return Futures.catchingAsync(
            radioFuture,
            Exception::class.java,
            { Futures.immediateFuture(listOf(firstItem)) },
            androidx.core.content.ContextCompat.getMainExecutor(context)
        )
    }

    private fun resolveQueueForItem(
        firstItem: MediaItem,
        mediaItems: List<MediaItem>
    ): ListenableFuture<List<MediaItem>> {
        Log.d(TAG, "Resolve queue for item")

        val extras = firstItem.requestMetadata.extras ?: firstItem.mediaMetadata.extras
        val parentId = extras?.getString("parent_id")

        val futureQueue: ListenableFuture<List<MediaItem>> = when {
            parentId?.startsWith(ConstantsAA.QUEUE_CACHED_SOURCE) == true -> {
                Log.d(TAG, "Fetching AA list source tracks for $parentId")
                val cachedItems = queueSourceCache[ConstantsAA.QUEUE_CACHED_SOURCE] ?: emptyList()
                Futures.immediateFuture(cachedItems)
            }

            firstItem.mediaId.startsWith(ConstantsAA.INSTANTMIX_SOURCE) -> {
                Log.d(TAG, "Fetching instant mix for $firstItem.mediaId")

                val withoutPrefix = firstItem.mediaId.removePrefix(ConstantsAA.INSTANTMIX_SOURCE)
                val countStr = withoutPrefix.substringAfter("[").substringBefore("]")
                val artistId = withoutPrefix.substringAfter("]")
                val count = countStr.toIntOrNull() ?: ConstantsAA.NUMBER_OF_TRACKS_IN_SMALL_MIX

                // connect handle
                MediaServiceExtensionRegistry.handler = TracksChangedExtension(automotiveRepository)

                Futures.transform(
                    automotiveRepository.getInstantMix(artistId, count),
                    { it.value ?: emptyList() },
                    MoreExecutors.directExecutor()
                )
            }

            firstItem.mediaId.startsWith(ConstantsAA.MADE_FOR_YOU_SOURCE) -> {
                Log.d(TAG, "Fetching MadeForYou for $firstItem.mediaId")

                val withoutPrefix = firstItem.mediaId.removePrefix(ConstantsAA.MADE_FOR_YOU_SOURCE)
                val countStr = withoutPrefix.substringAfter("[").substringBefore("]")
                val mixType = withoutPrefix.substringAfter("]")
                val count = countStr.toIntOrNull() ?: ConstantsAA.NUMBER_OF_TRACKS_IN_SMALL_MIX

                // connect handle
                MediaServiceExtensionRegistry.handler = TracksChangedExtension(automotiveRepository)

                Futures.transform(
                    automotiveRepository.getMadeForYou(mixType, count),
                    { it.value ?: emptyList() },
                    MoreExecutors.directExecutor()
                )
            }

            else -> {
                Log.d(TAG, "Fallback queue for item ${firstItem.mediaId}")
                val resolvedItems = ArrayList<MediaItem>()
                mediaItems.forEach { item ->
                    val sessionItem = item.localConfiguration?.uri?.let { item }
                        ?: automotiveRepository.getSessionMediaItem(item.mediaId)?.let { session ->
                            automotiveRepository.getMetadatas(session.timestamp!!)
                        }
                    sessionItem?.let { resolved ->
                        when (resolved) {
                            is List<*> -> resolvedItems.addAll(resolved.filterIsInstance<MediaItem>())
                            is MediaItem -> resolvedItems.add(resolved)
                            else -> { /* ignore */ }
                        }
                    }
                }
                if (resolvedItems.isEmpty()) resolvedItems.add(firstItem)
                Futures.immediateFuture(resolvedItems)
            }
        }

        return Futures.transform(
            futureQueue,
            { resolvedItems ->
                if (resolvedItems.isEmpty()) return@transform resolvedItems

                val startIndex = resolvedItems.indexOfFirst { it.mediaId == firstItem.mediaId }
                Log.d(TAG, "Start index for clicked item ${firstItem.mediaId} = $startIndex")
                if (startIndex <= 0) return@transform resolvedItems

                val children = resolvedItems.mapNotNull { MappingUtil.mapToChild(it) }
                if (children.isNotEmpty()) {
                    QueueRepository().insertAll(children, true, 0)
                }

                val firstResolved = resolvedItems[0]
                val extras = (firstResolved.mediaMetadata.extras ?: Bundle()).apply {
                    putInt(Constants.AA_START_INDEX, startIndex)
                }
                val newFirstResolved = firstResolved.buildUpon()
                    .setMediaMetadata(firstResolved.mediaMetadata.buildUpon().setExtras(extras).build())
                    .build()

                val updatedResolved = resolvedItems.toMutableList()
                updatedResolved[0] = newFirstResolved
                updatedResolved
            },
            MoreExecutors.directExecutor()
        )
    }

    // ─────────────────────────────────────────────────────────────
    // Android Auto — voice queries ("Hey Google, play ... on Tempus")
    // ─────────────────────────────────────────────────────────────

    private fun voiceQueryOf(item: MediaItem): String? {
        val query = item.requestMetadata.searchQuery ?: return null
        return if (item.mediaId.isBlank()) query.trim() else null
    }

    /**
     * Resolves a voice query to a queue and the index to start at. The future fails when nothing
     * playable was found (no match, empty album, server or network error): Media3 ignores a failed
     * request, so whatever is playing keeps playing instead of the player being cleared.
     */
    private fun resolveVoiceQuery(query: String): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        Log.d(TAG, "Resolving voice query \"$query\"")

        val routed: ListenableFuture<MediaSession.MediaItemsWithStartPosition> = if (query.isEmpty()) {
            // "Play some music" without specifics: same behaviour as the Random browse node
            startingAnywhere(toItemList(automotiveRepository.getRandomSongs(ConstantsAA.MAX_SHUFFLE_ITEMS)))
        } else Futures.transformAsync(
            automotiveRepository.search(query, ConstantsAA.ALBUM_ID, ConstantsAA.ARTIST_ID),
            { result ->
                val matches: List<MediaItem> = result?.value ?: emptyList()

                when (val route = VoiceQueryRouter.route(query, matches)) {
                    is VoiceRoute.Artist -> startingAnywhere(
                        Futures.transform(
                            toItemList(automotiveRepository.getInstantMix(route.artistId)),
                            { items ->
                                // connect handle so the mix keeps extending itself during playback;
                                // only once there is a mix, so a failed request leaves the current
                                // queue alone. It stays idle when the artist falls back to an album
                                if (items.isNotEmpty()) {
                                    MediaServiceExtensionRegistry.handler = TracksChangedExtension(automotiveRepository)
                                }
                                items
                            },
                            MoreExecutors.directExecutor()
                        )
                    )

                    is VoiceRoute.Album -> startingAnywhere(toItemList(automotiveRepository.getAlbumTracks(route.albumId)))

                    // explicit start index, so the requested song plays first even with shuffle on
                    is VoiceRoute.Songs -> Futures.immediateFuture(
                        MediaSession.MediaItemsWithStartPosition(
                            route.songs,
                            VoiceQueryRouter.songStartIndex(query, route.songs),
                            0
                        )
                    )
                }
            },
            MoreExecutors.directExecutor()
        )

        return Futures.transformAsync(
            routed,
            { resolved ->
                if (resolved.mediaItems.isEmpty()) {
                    Log.w(TAG, "Voice query \"$query\" found nothing playable, keeping current playback")
                    Futures.immediateFailedFuture(NoSuchElementException("Nothing playable for voice query"))
                } else {
                    Futures.immediateFuture(resolved)
                }
            },
            MoreExecutors.directExecutor()
        )
    }

    private fun startingAnywhere(
        future: ListenableFuture<List<MediaItem>>
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        return Futures.transform(
            future,
            { MediaSession.MediaItemsWithStartPosition(it, C.INDEX_UNSET, C.TIME_UNSET) },
            MoreExecutors.directExecutor()
        )
    }

    private fun toItemList(
        future: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>
    ): ListenableFuture<List<MediaItem>> {
        return Futures.transform(
            future,
            { it?.value ?: emptyList() },
            MoreExecutors.directExecutor()
        )
    }

    // ─────────────────────────────────────────────────────────────
    // Android Auto — search
    // ─────────────────────────────────────────────────────────────

    override fun onSearch(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<Void>> {
        session.notifySearchResultChanged(browser, query, 60, params)
        return Futures.immediateFuture(LibraryResult.ofVoid())
    }

    override fun onGetSearchResult(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        return MediaBrowserTree.search(query)
    }
}

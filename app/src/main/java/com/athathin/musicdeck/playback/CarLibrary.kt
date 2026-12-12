package com.athathin.musicdeck.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import com.athathin.musicdeck.data.Library
import com.athathin.musicdeck.data.Playlists
import com.athathin.musicdeck.data.Song
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * What a car's screen (Android Auto) can browse: playlists (yours, Favorites and the smart ones), albums, artists and all
 * songs. Picking a song plays its list from there, like on the phone; "Hey Google, play … on MusicDeck" searches your songs.
 * Ids: "pl:<name>", "al:<artist>|<album>", "ar:<artist>", "songs"; a song inside one is "<list id>#<index>".
 */
@UnstableApi
object CarLibrary : MediaLibrarySession.Callback {
    private const val ROOT = "root"
    private const val PLAYLISTS = "playlists"
    private const val ALBUMS = "albums"
    private const val ARTISTS = "artists"
    private const val SONGS = "songs"
    private const val SHUFFLE = "shuffle"

    private fun folder(id: String, title: String, subtitle: String? = null, type: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, artist: String? = null) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle).setArtist(artist).setIsBrowsable(true).setIsPlayable(false).setMediaType(type).build())
        .build()

    /** "<artist>|<album>" for a tagged album, "" for a song with no album tag. */
    private fun albumKey(s: Song) = if (s.album.isBlank()) "" else "${s.artistOrUnknown}|${s.album}"

    private fun playable(id: String, s: Song) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(s.title).setArtist(s.artistOrUnknown).setAlbumTitle(s.album.ifEmpty { null })
            .setSubtitle(s.artistOrUnknown + if (s.isStream) " · " + s.sourceName else "")
            .setIsBrowsable(false).setIsPlayable(true).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setArtworkUri(CoverProvider.uri(s.id))
            .build())
        .build()

    private fun lists() = Playlists.all() + Playlists.smart(Library.songs.value)

    /** The songs behind a list id, in order. */
    internal fun songsOf(listId: String): List<Song> {
        val all = Library.songs.value
        return when {
            listId == SONGS -> all.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
            listId.startsWith("pl:") -> lists().firstOrNull { it.name == listId.removePrefix("pl:") }?.songs.orEmpty()
            listId.startsWith("al:") -> listId.removePrefix("al:").let { key -> all.filter { albumKey(it) == key }.sortedWith(compareBy({ it.artistOrUnknown.lowercase() }, { it.track }, { it.title.lowercase() })) }
            listId.startsWith("ar:") -> listId.removePrefix("ar:").let { a -> all.filter { it.artistOrUnknown == a }.sortedWith(compareBy({ it.album }, { it.track })) }
            else -> emptyList()
        }
    }

    internal fun children(parentId: String): List<MediaItem> {
        val all = Library.songs.value
        return when (parentId) {
            ROOT -> listOf(
                folder(PLAYLISTS, "Playlists", type = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                folder(ALBUMS, "Albums", type = MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS),
                folder(ARTISTS, "Artists", type = MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS),
                folder(SONGS, "Songs"),
            )
            PLAYLISTS -> lists().filter { it.songs.isNotEmpty() }.map { folder("pl:" + it.name, it.name, "${it.songs.size} songs", MediaMetadata.MEDIA_TYPE_PLAYLIST) }
            // Songs without an album tag share one "No album" folder at the end, instead of one "Unknown album" per artist.
            ALBUMS -> all.groupBy(::albumKey).toSortedMap(compareBy<String>({ it.isEmpty() }, { it.lowercase() }))
                .map { (key, songs) ->
                    if (key.isEmpty()) folder("al:", "No album", "${songs.size} songs", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    else folder("al:$key", songs[0].album, songs[0].artistOrUnknown, MediaMetadata.MEDIA_TYPE_ALBUM, artist = songs[0].artistOrUnknown)
                }
            ARTISTS -> all.groupBy { it.artistOrUnknown }.toSortedMap(String.CASE_INSENSITIVE_ORDER)
                .map { (a, songs) -> folder("ar:$a", a, "${songs.size} songs", MediaMetadata.MEDIA_TYPE_ARTIST) }
            else -> {
                val songs = songsOf(parentId)
                val items = songs.mapIndexed { i, s -> playable("$parentId#$i", s) }
                // a list starts with "Shuffle"
                if (songs.size > 2) listOf(MediaItem.Builder().setMediaId("$parentId#$SHUFFLE")
                    .setMediaMetadata(MediaMetadata.Builder().setTitle("Shuffle").setSubtitle("${songs.size} songs").setIsBrowsable(false).setIsPlayable(true).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC).build()).build()) + items
                else items
            }
        }
    }

    /** Your songs matching a spoken or typed search (title, artist, album). */
    internal fun search(query: String): List<Song> {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val all = Library.songs.value
        // a playlist with that name plays as a whole
        lists().firstOrNull { it.name.equals(query.trim(), true) }?.let { return it.songs }
        return all.filter { s -> val text = "${s.title} ${s.artist} ${s.album}".lowercase(); words.all { it in text } }
            .sortedByDescending { s -> listOf(s.title, s.artist, s.album).count { it.equals(query.trim(), true) } }
    }

    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
        LiveLyrics.connected(controller)
        return super.onConnect(session, controller)
    }

    override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) = LiveLyrics.disconnected(controller).let { }

    override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> =
        Futures.immediateFuture(LibraryResult.ofItem(folder(ROOT, "MusicDeck"), params))

    override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val all = children(parentId)
        val from = (page.toLong() * pageSize).coerceAtMost(all.size.toLong()).toInt()
        val to = (from.toLong() + pageSize).coerceAtMost(all.size.toLong()).toInt()
        return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(all.subList(from, to)), params))
    }

    override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String): ListenableFuture<LibraryResult<MediaItem>> {
        val listId = mediaId.substringBeforeLast('#')
        val i = mediaId.substringAfterLast('#', "").toIntOrNull()
        val song = i?.let { songsOf(listId).getOrNull(it) }
        val item = if (song != null) playable(mediaId, song) else children(ROOT).firstOrNull { it.mediaId == mediaId } ?: folder(mediaId, mediaId)
        return Futures.immediateFuture(LibraryResult.ofItem(item, null))
    }

    override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> {
        session.notifySearchResultChanged(browser, query, search(query).size, params)
        return Futures.immediateFuture(LibraryResult.ofVoid())
    }

    override fun onGetSearchResult(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val found = search(query).mapIndexed { i, s -> playable("search:$query#$i", s) }
        val from = (page * pageSize).coerceAtMost(found.size)
        return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(found.subList(from, (from + pageSize).coerceAtMost(found.size))), params))
    }

    /**
     * The car (or the Assistant) asks to play something: a song plays its whole list from there; "Shuffle" plays the list
     * shuffled; a spoken search plays your matching songs (all your songs shuffled when nothing matches).
     */
    override fun onSetMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val first = mediaItems.firstOrNull()
        val query = first?.requestMetadata?.searchQuery
        val (songs, start, shuffle) = when {
            first == null -> Triple(emptyList(), 0, false)
            !query.isNullOrBlank() && first.mediaId.isEmpty() -> search(query).let { found -> if (found.isNotEmpty()) Triple(found, 0, false) else Triple(Library.songs.value, 0, true) }
            first.mediaId.startsWith("search:") -> Triple(search(first.mediaId.removePrefix("search:").substringBeforeLast('#')), first.mediaId.substringAfterLast('#').toIntOrNull() ?: 0, false)
            first.mediaId.endsWith("#$SHUFFLE") -> Triple(songsOf(first.mediaId.removeSuffix("#$SHUFFLE")), -1, true)
            first.mediaId.contains('#') -> Triple(songsOf(first.mediaId.substringBeforeLast('#')), first.mediaId.substringAfterLast('#').toIntOrNull() ?: 0, false)
            // the phone's own controller (a song id it set itself): leave it as it is
            else -> return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs))
        }
        if (songs.isEmpty()) return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(emptyList(), 0, 0))
        val (items, index) = Engine.queueFor(songs, if (start < 0) songs.indices.random() else start, shuffle)
        return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(items, index, 0))
    }

    /** Items added to the queue from the car: songs by their ids. */
    override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> {
        val resolved = mediaItems.map { item ->
            if (item.localConfiguration != null) return@map item
            val listId = item.mediaId.substringBeforeLast('#')
            val song = item.mediaId.substringAfterLast('#', "").toIntOrNull()?.let { songsOf(listId).getOrNull(it) } ?: Library.get(item.mediaId)
            if (song != null) Engine.queueFor(listOf(song), 0, false).first[0] else item
        }
        return Futures.immediateFuture(resolved.toMutableList())
    }
}

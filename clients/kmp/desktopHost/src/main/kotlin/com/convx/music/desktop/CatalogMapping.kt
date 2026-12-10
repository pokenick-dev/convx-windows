package com.convx.music.desktop

import com.convx.music.catalog.CatalogAlbumReference
import com.convx.music.catalog.CatalogArtist
import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogId
import com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER
import com.music.innertube.catalog.likeState as innertubeLikeState
import com.music.innertube.models.SongItem

/** A YouTube Music song as a catalog track, keeping album and artist ids (for "go to album/artist"). */
internal fun SongItem.toCatalogTrack(isInLibrary: Boolean? = null) = CatalogEntry.Track(
    id = CatalogId(YOUTUBE_MUSIC_PROVIDER, id),
    title = title,
    artworkUrls = listOf(thumbnail),
    artists = artists.map { artist -> CatalogArtist(artist.id?.let { CatalogId(YOUTUBE_MUSIC_PROVIDER, it) }, artist.name) },
    album = album?.let { CatalogAlbumReference(CatalogId(YOUTUBE_MUSIC_PROVIDER, it.id), it.name) },
    durationMillis = duration?.toLong()?.times(1_000L),
    isExplicit = explicit,
    isVideo = isVideoSong,
    isPlayable = !isUnavailable,
    isInLibrary = isInLibrary,
)

/** Whether the song is liked ("Me gusta") per YouTube's like button; null when it did not say. */
internal fun SongItem.likeState(): Boolean? = innertubeLikeState()

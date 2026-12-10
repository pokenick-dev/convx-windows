package com.music.innertube.library

import com.convx.music.library.MusicLibraryMutationError
import com.convx.music.library.MusicLibraryMutationResult
import com.convx.music.library.MusicLibraryRemoteDataSource
import com.music.innertube.InnertubeRepository
import kotlinx.coroutines.CancellationException

class InnertubeMusicLibraryDataSource(
    private val innertube: InnertubeRepository,
) : MusicLibraryRemoteDataSource {
    override suspend fun setSongSaved(songId: String, isSaved: Boolean): MusicLibraryMutationResult {
        if (songId.isBlank()) return MusicLibraryMutationResult.Failure(MusicLibraryMutationError.REJECTED)

        return try {
            // The heart is YouTube Music's "like" (it feeds "Liked songs"). Library add/remove needs
            // feedback tokens the next endpoint often omits, so it silently failed for most tracks.
            innertube.likeVideo(songId, like = isSaved).fold(
                onSuccess = { MusicLibraryMutationResult.Success },
                onFailure = { error -> error.toMusicLibraryMutationFailure() },
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            error.toMusicLibraryMutationFailure()
        }
    }
}

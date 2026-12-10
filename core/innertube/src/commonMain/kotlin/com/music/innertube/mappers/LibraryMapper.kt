package com.music.innertube.mappers

import com.music.innertube.InnerTube
import com.music.innertube.LibraryFilter
import com.music.innertube.models.ArtistItem
import com.music.innertube.models.GridRenderer
import com.music.innertube.models.MusicShelfRenderer
import com.music.innertube.models.YouTubeClient.Companion.WEB_REMIX
import com.music.innertube.models.getContinuation
import com.music.innertube.models.response.BrowseResponse
import com.music.innertube.pages.HistoryPage
import com.music.innertube.pages.LibraryContinuationPage
import com.music.innertube.pages.LibraryPage
import io.ktor.client.call.body

internal object LibraryMapper {
    suspend fun library(innerTube: InnerTube, browseId: String, tabIndex: Int): Result<LibraryPage> {
        return runCatching {
            val response = innerTube.browse(
                client = WEB_REMIX,
                browseId = browseId,
                setLogin = true
            ).body<BrowseResponse>()

            val tabs = response.contents?.singleColumnBrowseResultsRenderer?.tabs

            val sections = tabs?.getOrNull(tabIndex)?.tabRenderer?.content?.sectionListRenderer?.contents
            // The grid/shelf is not always the first section (YouTube can put a header or filter
            // section before it), so pick the first one that actually holds items.
            val contents = sections?.firstOrNull { it.gridRenderer != null || it.musicShelfRenderer != null }
                ?: sections?.firstOrNull()

            when {
                contents?.gridRenderer != null -> {
                    val gridItems = contents.gridRenderer.items
                    val twoRowItems = gridItems.mapNotNull(GridRenderer.Item::musicTwoRowItemRenderer)
                    val parsedItems = twoRowItems.mapNotNull { LibraryPage.fromMusicTwoRowItemRenderer(it) }
                    LibraryPage(
                        items = parsedItems,
                        continuation = contents.gridRenderer.continuations?.getContinuation()
                    )
                }

                else -> { // contents?.musicShelfRenderer != null
                    val shelfContents = contents?.musicShelfRenderer?.contents
                    // An empty collection (e.g. no saved albums) comes back as just a message section.
                    if (shelfContents == null && sections.orEmpty().isNotEmpty() &&
                        sections.orEmpty().all { it.itemSectionRenderer != null && it.gridRenderer == null && it.musicShelfRenderer == null }
                    ) {
                        return@runCatching LibraryPage(items = emptyList(), continuation = null)
                    }
                    if (shelfContents == null) {
                        val kinds = sections.orEmpty().joinToString { section ->
                            listOfNotNull(
                                "grid".takeIf { section.gridRenderer != null },
                                "shelf".takeIf { section.musicShelfRenderer != null },
                                "itemSection".takeIf { section.itemSectionRenderer != null },
                                "carousel".takeIf { section.musicCarouselShelfRenderer != null },
                            ).joinToString("+").ifEmpty { "other" }
                        }
                        throw IllegalStateException("No content found for browseId=$browseId (tabs=${tabs?.size}, sections=[$kinds])")
                    }
                    val listItemRenderers = shelfContents.mapNotNull(MusicShelfRenderer.Content::musicResponsiveListItemRenderer)

                    val parsedItems = listItemRenderers.mapNotNull(LibraryPage::fromMusicResponsiveListItemRenderer)
                    LibraryPage(
                        items = parsedItems,
                        continuation = contents.musicShelfRenderer.continuations?.getContinuation()
                    )
                }
            }
        }
    }

    suspend fun libraryContinuation(innerTube: InnerTube, continuation: String) = runCatching {
        val response = innerTube.browse(
            client = WEB_REMIX,
            continuation = continuation,
            setLogin = true
        ).body<BrowseResponse>()

        val contents = response.continuationContents

        when {
            contents?.gridContinuation != null -> {
                LibraryContinuationPage(
                    items = contents.gridContinuation.items
                        .mapNotNull (GridRenderer.Item::musicTwoRowItemRenderer)
                        .mapNotNull { LibraryPage.fromMusicTwoRowItemRenderer(it) },
                    continuation = contents.gridContinuation.continuations?.getContinuation()
                )
            }

            else -> { // contents?.musicShelfContinuation != null
                LibraryContinuationPage(
                    items = contents?.musicShelfContinuation?.contents!!
                        .mapNotNull (MusicShelfRenderer.Content::musicResponsiveListItemRenderer)
                        .mapNotNull { LibraryPage.fromMusicResponsiveListItemRenderer(it) },
                    continuation = contents.musicShelfContinuation.continuations?.getContinuation()
                )
            }
        }
    }

    suspend fun libraryRecentActivity(innerTube: InnerTube): Result<LibraryPage> = runCatching {
        val continuation = LibraryFilter.FILTER_RECENT_ACTIVITY.value

        val response = innerTube.browse(
            client = WEB_REMIX,
            continuation = continuation,
            setLogin = true
        ).body<BrowseResponse>()

        val gridItems = response.continuationContents?.sectionListContinuation?.contents?.firstOrNull()
            ?.gridRenderer?.items
        
        if (gridItems == null) {
            return@runCatching LibraryPage(
                items = emptyList(),
                continuation = null
            )
        }
        
        val items = gridItems.mapNotNull {
            it.musicTwoRowItemRenderer?.let { renderer ->
                LibraryPage.fromMusicTwoRowItemRenderer(renderer)
            }
        }.toMutableList()

        // Fetch the full artist for its play endpoint, but keep the library's square thumbnail.
        items.forEachIndexed { index, item ->
            if (item is ArtistItem) {
                ArtistMapper.artist(innerTube, item.id).getOrNull()?.artist?.let { fetchedArtist ->
                    items[index] = fetchedArtist.copy(thumbnail = item.thumbnail)
                }
            }
        }

        LibraryPage(
            items = items,
            continuation = null
        )
    }

    suspend fun musicHistory(innerTube: InnerTube): Result<HistoryPage> = runCatching {
        val response = innerTube.browse(
            client = WEB_REMIX,
            browseId = "FEmusic_history",
            setLogin = true
        ).body<BrowseResponse>()

        HistoryPage(
            sections = response.contents?.singleColumnBrowseResultsRenderer?.tabs?.firstOrNull()
                ?.tabRenderer?.content?.sectionListRenderer?.contents
                ?.mapNotNull {
                    it.musicShelfRenderer?.let { musicShelfRenderer ->
                        HistoryPage.fromMusicShelfRenderer(musicShelfRenderer)
                    }
                }
        )
    }
}

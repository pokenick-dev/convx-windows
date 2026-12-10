package com.music.innertube

import com.music.innertube.catalog.likeState
import com.music.innertube.models.Menu
import com.music.innertube.models.SongItem
import com.music.innertube.pages.PageHelper
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * "Me gusta" comes from the row's like button. The library toggle carries both its tokens (default and
 * toggled action) whatever the state, so it cannot tell it, and saving to the library is not liking anyway.
 */
class LibraryTokensTest {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    /** A song row's menu as YouTube Music sends it: library toggle in the items, like button on top. */
    private fun menu(likeStatus: String?, libraryIcon: String? = "LIBRARY_ADD"): Menu.MenuRenderer {
        val items = buildList {
            add("""{"menuNavigationItemRenderer":{"text":{"runs":[{"text":"Ir al álbum"}]},"icon":{"iconType":"ALBUM"},"navigationEndpoint":{}}}""")
            if (libraryIcon != null) add(
                """{"toggleMenuServiceItemRenderer":{"defaultIcon":{"iconType":"$libraryIcon"},
                   "defaultServiceEndpoint":{"feedbackEndpoint":{"feedbackToken":"first"}},
                   "toggledServiceEndpoint":{"feedbackEndpoint":{"feedbackToken":"second"}}}}""",
            )
        }.joinToString(",")
        val buttons = likeStatus?.let { """[{"likeButtonRenderer":{"likeStatus":"$it","target":{"videoId":"v"}}}]""" } ?: "[]"
        return json.decodeFromString<Menu.MenuRenderer>("""{"items":[$items],"topLevelButtons":$buttons}""")
    }

    private fun liked(menu: Menu.MenuRenderer) = PageHelper.extractLibraryTokensFromMenuItems(menu.items, menu.topLevelButtons).liked

    @Test
    fun theLikeButtonTellsMeGusta() {
        assertEquals(true, liked(menu("LIKE")))
        assertEquals(false, liked(menu("INDIFFERENT")))
        assertEquals(false, liked(menu("DISLIKE")))
    }

    @Test
    fun theLibraryToggleDoesNotMakeASongLiked() {
        // Both tokens are there whether or not the song is liked.
        val tokens = PageHelper.extractLibraryTokensFromMenuItems(menu("INDIFFERENT").items, menu("INDIFFERENT").topLevelButtons)
        assertEquals("first", tokens.addToken)
        assertEquals("second", tokens.removeToken)
        assertEquals(false, tokens.liked)
        assertEquals(false, liked(menu("INDIFFERENT", libraryIcon = "LIBRARY_SAVED")))
    }

    @Test
    fun noLikeButtonSaysNothing() {
        assertNull(liked(menu(null)))
        assertNull(PageHelper.extractLibraryTokensFromMenuItems(null).liked)
        // Without items but with a like button, the button still counts.
        assertEquals(true, PageHelper.extractLibraryTokensFromMenuItems(null, menu("LIKE").topLevelButtons).liked)
    }

    @Test
    fun theHeartOfASongIsItsLikeState() {
        fun song(liked: Boolean?) =
            SongItem("id", "t", emptyList(), thumbnail = "", libraryAddToken = "a", libraryRemoveToken = "r", liked = liked)
        assertEquals(true, song(true).likeState())
        assertEquals(false, song(false).likeState())
        assertNull(song(null).likeState())
    }
}

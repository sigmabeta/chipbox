package net.sigmabeta.chipbox.features.gamedetail

import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.components.CtaListModel
import net.sigmabeta.sage.components.LabelValueListModel
import net.sigmabeta.sage.components.ListModel
import net.sigmabeta.sage.components.LoadingItemListModel
import net.sigmabeta.sage.components.LoadingType
import net.sigmabeta.sage.components.NameCaptionValueListModel
import net.sigmabeta.sage.components.SectionHeaderListModel
import net.sigmabeta.sage.components.SectionListModel
import net.sigmabeta.sage.testing.FakeStringProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GameDetailStateTest {

    @Test
    fun `loading CTA section shows one placeholder per rendered CTA row`() {
        val section = sectionWithOperationName(loadingState(), "section.cta")

        val placeholders = section.sectionItems.filterIsInstance<LoadingItemListModel>()
        assertEquals(List(4) { LoadingType.CTA }, placeholders.map { it.loadingType })
        assertEquals(listOf(0, 1, 2, 3), placeholders.map { it.loadPositionOffset })
        assertTrue(section.sectionItems.none { it is SectionHeaderListModel })
    }

    @Test
    fun `loading details section shows a header and one placeholder per info row`() {
        val section = sectionWithOperationName(loadingState(), "section.details")

        val header = section.sectionItems.first() as LoadingItemListModel
        assertEquals(LoadingType.SECTION_HEADER, header.loadingType)
        assertEquals("section.details.section.header", header.loadOperationName)
        val placeholders = section.sectionItems.drop(1).filterIsInstance<LoadingItemListModel>()
        assertEquals(List(4) { LoadingType.LABEL_VALUE }, placeholders.map { it.loadingType })
        assertEquals(listOf(0, 1, 2, 3), placeholders.map { it.loadPositionOffset })
    }

    @Test
    fun `loaded CTA and details sections have the same row counts as their placeholders`() {
        val game = Game(
            id = 1L,
            title = "Chrono Trigger",
            photoUrl = null,
            artists = emptyList<Artist>(),
            tracks = emptyList<Track>(),
            copyright = "© 1995 Square",
            releaseDate = "1995",
            genre = "RPG",
            titleJp = "クロノ・トリガー",
        )
        val state = GameDetailState(
            game = LCE.Content(game),
            tracks = LCE.Content(emptyList()),
            artists = LCE.Content(emptyList()),
        )
        val sections = state.toListItems(FakeStringProvider.ids()).filterIsInstance<SectionListModel>()

        val ctaSection = sections.single { section -> section.sectionItems.any { it is CtaListModel } }
        assertEquals(4, ctaSection.sectionItems.count { it is CtaListModel })

        val infoSection = sections.single { section -> section.sectionItems.any { it is LabelValueListModel } }
        assertTrue(infoSection.sectionItems.first() is SectionHeaderListModel)
        assertEquals(4, infoSection.sectionItems.count { it is LabelValueListModel })
    }

    @Test
    fun `multi-artist track caption shows only the primary artist`() {
        val primary = Artist(id = 1L, name = "Primary Artist", photoUrl = null, tracks = null, games = null)
        val featured = Artist(id = 2L, name = "Featured Artist", photoUrl = null, tracks = null, games = null)
        val track = Track(
            id = 1L,
            path = "/library/song.spc",
            source = "test",
            title = "Opening Theme",
            trackLengthMs = 65_000L,
            trackNumber = 1,
            fadeLengthMs = 0L,
            game = null,
            artists = listOf(primary, featured),
            platform = Platform.OTHER,
        )
        val game = Game(
            id = 1L,
            title = "Chrono Trigger",
            photoUrl = null,
            artists = listOf(primary, featured),
            tracks = listOf(track),
        )
        val state = GameDetailState(
            game = LCE.Content(game),
            tracks = LCE.Content(listOf(track)),
            artists = LCE.Content(listOf(primary, featured)),
        )

        val row = state.toListItems(FakeStringProvider.ids())
            .filterIsInstance<SectionListModel>()
            .flatMap { it.sectionItems }
            .filterIsInstance<NameCaptionValueListModel>()
            .single { it.name == "Opening Theme" }

        assertEquals("Primary Artist", row.caption)
        assertFalse(featured.name in row.caption, "caption must not join multiple artists")
        assertFalse("," in row.caption)
    }

    private fun loadingState(): List<ListModel> {
        val loading = LCE.Loading("game_detail.load")
        return GameDetailState(game = loading, tracks = loading, artists = loading)
            .toListItems(FakeStringProvider.ids())
    }

    private fun sectionWithOperationName(items: List<ListModel>, operationName: String): SectionListModel =
        items.filterIsInstance<SectionListModel>().single { section ->
            section.sectionItems.any { it is LoadingItemListModel && it.loadOperationName == operationName }
        }
}

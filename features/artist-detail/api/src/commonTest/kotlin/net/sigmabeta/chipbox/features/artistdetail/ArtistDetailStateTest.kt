package net.sigmabeta.chipbox.features.artistdetail

import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.components.CtaListModel
import net.sigmabeta.sage.components.ListModel
import net.sigmabeta.sage.components.LoadingItemListModel
import net.sigmabeta.sage.components.LoadingType
import net.sigmabeta.sage.components.SectionHeaderListModel
import net.sigmabeta.sage.components.SectionListModel
import net.sigmabeta.sage.testing.FakeStringProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArtistDetailStateTest {

    @Test
    fun `loading CTA section shows one placeholder per rendered CTA row`() {
        val loading = LCE.Loading("artist_detail.load")
        val state = ArtistDetailState(artist = loading, tracks = loading, games = loading)

        val section = state.toListItems(FakeStringProvider.ids())
            .filterIsInstance<SectionListModel>()
            .single { section ->
                section.sectionItems.any { it is LoadingItemListModel && it.loadOperationName == "section.cta" }
            }

        val placeholders = section.sectionItems.filterIsInstance<LoadingItemListModel>()
        assertEquals(List(4) { LoadingType.CTA }, placeholders.map { it.loadingType })
        assertEquals(listOf(0, 1, 2, 3), placeholders.map { it.loadPositionOffset })
        assertTrue(section.sectionItems.none { it is SectionHeaderListModel })
    }

    @Test
    fun `loaded CTA section has the same row count as its placeholders`() {
        val artist = Artist(
            id = 1L,
            name = "Yasunori Mitsuda",
            photoUrl = null,
            tracks = emptyList(),
            games = emptyList(),
        )
        val state = ArtistDetailState(
            artist = LCE.Content(artist),
            tracks = LCE.Content(emptyList()),
            games = LCE.Content(emptyList()),
        )
        val ctaSection = state.toListItems(FakeStringProvider.ids())
            .filterIsInstance<SectionListModel>()
            .single { section -> section.sectionItems.any { it is CtaListModel } }

        assertEquals(4, ctaSection.sectionItems.count { it is CtaListModel })
    }
}

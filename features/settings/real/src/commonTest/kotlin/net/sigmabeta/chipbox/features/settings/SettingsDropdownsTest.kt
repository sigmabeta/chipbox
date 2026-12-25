package net.sigmabeta.chipbox.features.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import net.sigmabeta.chipbox.debug.GeneratorSource
import net.sigmabeta.chipbox.debug.RepositorySource
import net.sigmabeta.chipbox.settings.ResamplerMode
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.ui.fonts.ChipboxFont
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.components.DropdownSettingListModel
import net.sigmabeta.sage.components.NameCaptionListModel
import net.sigmabeta.sage.components.SingleTextListModel
import net.sigmabeta.sage.settings.ThemeMode
import net.sigmabeta.sage.testing.FakeStringProvider
import net.sigmabeta.sage.ui.settings.SageSettingsAction
import net.sigmabeta.sage.ui.settings.SageSettingsState

/** Pins the dropdown rows [SettingsState] renders: their options, order, selection and actions. */
class SettingsDropdownsTest {

    @Test
    fun `the shared theme dropdown lists every mode in order and selects the current one`() {
        val dropdown = dropdown(testSettingsState(themeMode = ThemeMode.DARK), "sage.settings.theme")

        assertEquals(listOf("THEME_SYSTEM", "THEME_LIGHT", "THEME_DARK"), dropdown.labels())
        assertEquals("LABEL_THEME", dropdown.name)
        assertEquals(2, dropdown.selectedPosition)
        assertEquals(
            listOf(ThemeMode.SYSTEM, ThemeMode.LIGHT, ThemeMode.DARK).map { SageSettingsAction.ThemeSelected(it) },
            dropdown.optionActions(),
        )
        assertEquals(
            listOf(false, false, true),
            dropdown.options.map { (it.second as SingleTextListModel).active },
        )
        assertEquals(
            SageSettingsAction.DropdownExpandClicked("sage.settings.theme"),
            dropdown.onExpandClicked,
        )
    }

    @Test
    fun `the resampler dropdown lists every mode in order and selects the current one`() {
        val dropdown = dropdown(
            testSettingsState(SettingsState(resamplerMode = ResamplerMode.CUBIC)),
            ChipboxStringId.SETTINGS_LABEL_RESAMPLER.name,
        )

        assertEquals(
            listOf("SETTINGS_RESAMPLER_OS", "SETTINGS_RESAMPLER_LINEAR", "SETTINGS_RESAMPLER_CUBIC"),
            dropdown.labels(),
        )
        assertEquals(ResamplerMode.CUBIC.ordinal, dropdown.selectedPosition)
        assertEquals(
            ResamplerMode.entries.map { SettingsAction.ResamplerModeSelected(it) },
            dropdown.optionActions(),
        )
    }

    @Test
    fun `a font dropdown shows every font with its description, and the default when none is stored`() {
        val dropdown = dropdown(
            testSettingsState(SettingsState(brandFont = null)),
            ChipboxStringId.SETTINGS_LABEL_BRAND_FONT.name,
        )

        assertEquals(ChipboxFont.entries.map { it.fontName }, dropdown.labels())
        assertEquals(ChipboxFont.entries.indexOf(ChipboxFont.DEFAULT_BRAND), dropdown.selectedPosition)
        val rows = dropdown.options.map { assertIs<NameCaptionListModel>(it.second) }
        assertEquals(ChipboxFont.entries.map { it.description }, rows.map { it.caption })
        assertEquals(ChipboxFont.entries.map { SettingsAction.BrandFontSelected(it) }, rows.map { it.clickAction })
        assertEquals(1, rows.count { it.active })
    }

    @Test
    fun `a font dropdown selects the stored font`() {
        val stored = ChipboxFont.entries.last()
        val dropdown = dropdown(
            testSettingsState(SettingsState(plainFont = stored.name)),
            ChipboxStringId.SETTINGS_LABEL_PLAIN_FONT.name,
        )

        assertEquals(ChipboxFont.entries.indexOf(stored), dropdown.selectedPosition)
        assertEquals(
            ChipboxFont.entries.map { SettingsAction.PlainFontSelected(it) },
            dropdown.options.map { (it.second as NameCaptionListModel).clickAction },
        )
    }

    @Test
    fun `the debug source dropdowns keep their labels and apply the picked source`() {
        val state = testSettingsState(
            SettingsState(repositorySource = RepositorySource.MEMORY),
            developerVisible = true,
        )

        val repository = dropdown(state, "debug.repository_source")
        assertEquals(listOf("Real", "Memory", "Random"), repository.labels())
        assertEquals(RepositorySource.MEMORY.ordinal, repository.selectedPosition)
        assertEquals(
            RepositorySource.entries.map { SettingsAction.RepositorySourceSelected(it) },
            repository.optionActions(),
        )

        val generator = dropdown(state, "debug.generator_source")
        assertEquals(listOf("Real", "Fake"), generator.labels())
        assertEquals(
            GeneratorSource.entries.map { SettingsAction.GeneratorSourceSelected(it) },
            generator.optionActions(),
        )
    }

    @Test
    fun `only the dropdown whose id is expanded renders expanded, and its header toggles it`() {
        val id = ChipboxStringId.SETTINGS_LABEL_RESAMPLER.name
        val state = testSettingsState(expandedDropdownId = id)

        val resampler = dropdown(state, id)
        assertTrue(resampler.expanded)
        assertEquals(SageSettingsAction.DropdownExpandClicked(id), resampler.onExpandClicked)
        assertFalse(dropdown(state, "sage.settings.theme").expanded)
    }

    private fun dropdown(state: SageSettingsState<SettingsState>, settingId: String): DropdownSettingListModel =
        state.toListItems(FakeStringProvider.ids())
            .filterIsInstance<DropdownSettingListModel>()
            .single { it.settingId == settingId }

    private fun DropdownSettingListModel.labels() = options.map { it.first }

    private fun DropdownSettingListModel.optionActions(): List<SageAction> =
        options.map { (it.second as SingleTextListModel).clickAction }
}

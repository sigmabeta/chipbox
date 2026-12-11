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

/** Pins the dropdown rows [SettingsState] renders: their options, order, selection and actions. */
class SettingsDropdownsTest {

    @Test
    fun `the theme dropdown lists every mode in order and selects the current one`() {
        val dropdown = dropdown(SettingsState(themeMode = ThemeMode.DARK), ChipboxStringId.SETTINGS_LABEL_THEME.name)

        assertEquals(listOf("SETTINGS_THEME_LIGHT", "SETTINGS_THEME_DARK", "SETTINGS_THEME_SYSTEM"), dropdown.labels())
        assertEquals(ThemeMode.DARK.ordinal, dropdown.selectedPosition)
        assertEquals(
            ThemeMode.entries.map { SettingsAction.ThemeModeSelected(it) },
            dropdown.optionActions(),
        )
        assertEquals(
            listOf(false, true, false),
            dropdown.options.map { (it.second as SingleTextListModel).active },
        )
    }

    @Test
    fun `the resampler dropdown lists every mode in order and selects the current one`() {
        val dropdown = dropdown(
            SettingsState(resamplerMode = ResamplerMode.CUBIC),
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
        val dropdown = dropdown(SettingsState(brandFont = null), ChipboxStringId.SETTINGS_LABEL_BRAND_FONT.name)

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
            SettingsState(plainFont = stored.name),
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
        val state = SettingsState(shouldShowDebug = true, repositorySource = RepositorySource.MEMORY)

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
        val id = ChipboxStringId.SETTINGS_LABEL_THEME.name
        val state = SettingsState(expandedDropdownId = id)

        val theme = dropdown(state, id)
        assertTrue(theme.expanded)
        assertEquals(SettingsAction.DropdownExpandClicked(id), theme.onExpandClicked)
        assertFalse(dropdown(state, ChipboxStringId.SETTINGS_LABEL_RESAMPLER.name).expanded)
    }

    private fun dropdown(state: SettingsState, settingId: String): DropdownSettingListModel =
        state.toListItems(FakeStringProvider.ids())
            .filterIsInstance<DropdownSettingListModel>()
            .single { it.settingId == settingId }

    private fun DropdownSettingListModel.labels() = options.map { it.first }

    private fun DropdownSettingListModel.optionActions(): List<SageAction> =
        options.map { (it.second as SingleTextListModel).clickAction }
}

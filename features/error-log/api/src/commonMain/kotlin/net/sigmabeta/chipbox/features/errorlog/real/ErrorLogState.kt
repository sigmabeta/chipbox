package net.sigmabeta.chipbox.features.errorlog.real

import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.components.EmptyStateListModel
import net.sigmabeta.sage.components.ListModel
import net.sigmabeta.sage.components.NameCaptionValueListModel
import net.sigmabeta.sage.components.TitleBarModel
import net.sigmabeta.sage.list.ListState
import net.sigmabeta.sage.logging.HatchetError
import net.sigmabeta.sage.ui.Icon
import net.sigmabeta.sage.ui.StringProvider

data class ErrorLogState(
    val errors: List<HatchetError> = emptyList(),
) : ListState() {
    override fun title(stringProvider: StringProvider) = TitleBarModel(
        title = stringProvider.getString(ChipboxStringId.ERROR_LOG_SCREEN_TITLE),
        shouldShowBack = true,
    )

    override fun toListItems(stringProvider: StringProvider): List<ListModel> {
        if (errors.isEmpty()) {
            return listOf(
                EmptyStateListModel(
                    icon = Icon.Warning,
                    explanation = stringProvider.getString(ChipboxStringId.ERROR_LOG_EMPTY),
                    showCrossOut = false,
                )
            )
        }
        // dataId is the list index: Hatchet's recent-errors buffer is a fixed snapshot here, so the
        // position is stable and unique (two identical errors would collide on hashCode).
        return errors.mapIndexed { index, error -> errorRow(index, error) }
    }

    // Each field carries one datum: the message as name, the wall-clock time as caption, and the
    // tag (or thread when no tag is present) as the trailing value. tag/thread are blank for the
    // commonMain Hatchets (BasicHatchet/BluntHatchet, which don't walk the stack).
    private fun errorRow(index: Int, error: HatchetError) = NameCaptionValueListModel(
        dataId = index.toLong(),
        name = error.message,
        caption = formatErrorTimestamp(error.timestamp),
        value = error.tag.ifBlank { error.thread },
        clickAction = SageAction.Noop,
    )
}

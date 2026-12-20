package net.sigmabeta.chipbox.features.errorlog.real

import net.sigmabeta.sage.components.EmptyStateListModel
import net.sigmabeta.sage.components.NameCaptionValueListModel
import net.sigmabeta.sage.logging.HatchetError
import net.sigmabeta.sage.testing.FakeStringProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class ErrorLogStateTest {

    private val error = HatchetError(
        timestamp = 1_780_842_181_000L,
        tag = "SomeTag",
        thread = "main",
        message = "Something went wrong",
    )

    @Test
    fun `each field carries one datum instead of joining timestamp tag and thread`() {
        val row = ErrorLogState(listOf(error)).toListItems(FakeStringProvider.ids()).single()
        val value = assertIs<NameCaptionValueListModel>(row)

        assertEquals(0L, value.dataId)
        assertEquals("Something went wrong", value.name)
        assertEquals(formatErrorTimestamp(error.timestamp), value.caption)
        assertEquals("SomeTag", value.value)
        assertFalse(" · " in value.caption, "caption must not join facts")
        assertFalse(" · " in value.value, "value must not join facts")
        assertFalse("SomeTag" in value.caption)
        assertFalse("main" in value.caption)
    }

    @Test
    fun `value falls back to the thread when there is no tag`() {
        val value = assertIs<NameCaptionValueListModel>(
            ErrorLogState(listOf(error.copy(tag = "", thread = "worker-1")))
                .toListItems(FakeStringProvider.ids())
                .single(),
        )

        assertEquals("worker-1", value.value)
        assertFalse(" · " in value.caption)
    }

    @Test
    fun `untagged and threadless errors leave the value empty`() {
        val value = assertIs<NameCaptionValueListModel>(
            ErrorLogState(listOf(error.copy(tag = "", thread = "")))
                .toListItems(FakeStringProvider.ids())
                .single(),
        )

        assertEquals("", value.value)
    }

    @Test
    fun `empty error log renders the empty state`() {
        val row = ErrorLogState().toListItems(FakeStringProvider.ids()).single()
        assertIs<EmptyStateListModel>(row)
    }
}

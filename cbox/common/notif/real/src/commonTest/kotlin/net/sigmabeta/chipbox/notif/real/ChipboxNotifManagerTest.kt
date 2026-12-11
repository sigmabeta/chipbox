package net.sigmabeta.chipbox.notif.real

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.notif.Notif
import net.sigmabeta.chipbox.notif.NotifCategory
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.storage.common.Storage
import net.sigmabeta.sage.testing.FakeStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ChipboxNotifManagerTest {

    @Test
    fun `add and remove update the state`() = runTest {
        val manager = managerOver(FakeStorage())

        manager.addNotif(notif(1L))
        assertEquals(setOf(1L), manager.notifState.value.notifs.keys)

        manager.removeNotif(1L)
        assertTrue(manager.notifState.value.notifs.isEmpty())
    }

    @Test
    fun `one-time notifications are dropped on the next launch but persistent ones survive`() = runTest {
        val storage = FakeStorage()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))

        val beforeRestart = chipboxNotifManager(storage, scope, BluntHatchet())
        beforeRestart.addNotif(notif(1L, isOneTime = true))
        beforeRestart.addNotif(notif(2L, isOneTime = false))

        val afterRestart = chipboxNotifManager(storage, scope, BluntHatchet())
        assertEquals(setOf(2L), afterRestart.notifState.value.notifs.keys)
    }

    @Test
    fun `a blob in the format earlier releases stored still loads`() = runTest {
        // Exactly the shape the old hand-rolled manager wrote: no actionLabel/action keys at all.
        val storage = FakeStorage()
        storage.saveString(
            "notif.state",
            """{"notifs":{"1":{"id":1,"title":"NOTIF_SCAN_FAILED_TITLE","description":"gone","category":"ERROR",""" +
                """"isOneTime":true},"2":{"id":2,"title":"NOTIF_SCAN_FAILED_TITLE","description":"stays",""" +
                """"category":"INFO"}}}""",
        )

        val manager = managerOver(storage)

        assertEquals(setOf(2L), manager.notifState.value.notifs.keys)
        assertEquals(
            Notif(2L, ChipboxStringId.NOTIF_SCAN_FAILED_TITLE, "stays", NotifCategory.INFO),
            manager.notifState.value.notifs[2L],
        )
    }

    @Test
    fun `what is written stays under the same key with the same fields`() = runTest {
        val storage = FakeStorage()

        managerOver(storage).addNotif(notif(7L, isOneTime = true))

        val written = storage.savedStringFlow("notif.state").first()!!
        val fields = listOf(
            """"id":7""",
            """"title":"NOTIF_SCAN_FAILED_TITLE"""",
            """"description":"n7"""",
            """"category":"ERROR"""",
            """"isOneTime":true""",
        )
        fields.forEach { assertTrue(it in written, "$it missing from $written") }
    }

    private fun managerOver(storage: Storage) = chipboxNotifManager(
        storage = storage,
        scope = CoroutineScope(UnconfinedTestDispatcher()),
        hatchet = BluntHatchet(),
    )

    private fun notif(id: Long, isOneTime: Boolean = false) = Notif(
        id = id,
        title = ChipboxStringId.NOTIF_SCAN_FAILED_TITLE,
        description = "n$id",
        category = NotifCategory.ERROR,
        isOneTime = isOneTime,
    )
}

package net.sigmabeta.chipbox.telemetry.real

import kotlinx.coroutines.flow.MutableStateFlow
import net.sigmabeta.sage.analytics.Analytics
import net.sigmabeta.sage.analytics.AnalyticsScreenId
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.appcomm.SageEvent

/** An [Analytics] that calls [initial] until [attach] swaps in the reporter's. */
internal class DeferredAnalytics(initial: Analytics) : Analytics {
    private val target = MutableStateFlow(initial)

    fun attach(analytics: Analytics) {
        target.value = analytics
    }

    override fun logScreenView(action: SageAction, screen: AnalyticsScreenId) =
        target.value.logScreenView(action, screen)

    override fun logAction(action: SageAction, fromScreen: AnalyticsScreenId) =
        target.value.logAction(action, fromScreen)

    override fun logEvent(event: SageEvent) = target.value.logEvent(event)

    override fun logAutoRefresh() = target.value.logAutoRefresh()

    override fun logError(failedOperationName: String, errorString: String, error: Throwable) =
        target.value.logError(failedOperationName, errorString, error)
}

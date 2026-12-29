package net.sigmabeta.chipbox

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import dev.zacsweers.metrox.viewmodel.LocalMetroViewModelFactory
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.common.appui.api.ChipboxAppUi
import net.sigmabeta.chipbox.common.appui.api.ChipboxAppUiViewModel
import net.sigmabeta.chipbox.common.appui.api.toShellTarget
import net.sigmabeta.chipbox.common.ui.components.api.ProvideChipboxText
import net.sigmabeta.chipbox.services.api.ChipboxPlaybackService
import net.sigmabeta.chipbox.webroutes.ChipboxDeepLink
import net.sigmabeta.sage.android.firstcontent.firstContentReporter
import net.sigmabeta.sage.ui.composables.subs.LocalFirstContentReporter
import net.sigmabeta.sage.ui.perf.LocalLogger
import net.sigmabeta.sage.ui.tabshell.MutableShellDeepLinkSource
import net.sigmabeta.sage.ui.themes.ThemedSystemBars

class MainActivity : ComponentActivity() {
    /**
     * This Activity's one-shot launch-link source. Per Activity rather than app-scoped: a
     * `FLAG_ACTIVITY_CLEAR_TASK` relaunch creates a new Activity while the outgoing shell may
     * still be collecting, and a shared source would let the outgoing shell consume the new link.
     */
    private val deepLinks = MutableShellDeepLinkSource()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    // In benchmark builds, report the app fully drawn the first time a grid cell shows real content
    // — the "first content" the device startup macrobenchmark measures (StartupTimingMetric's
    // `timeToFullDisplayMs`). A fresh guard per Activity instance, so every warm relaunch reports
    // again. Outside the benchmark build the reporter is null and costs nothing.
    private val firstContentReporter = firstContentReporter(enabled = BuildFlags.BENCHMARK)

    // Hardware-keyboard back keys (Escape/Backspace) for parity with desktop. onKeyDown is reached
    // only when the focused view didn't consume the key, so a focused text field keeps Backspace
    // for editing. extraBufferCapacity = 1 lets tryEmit deliver to the shell's collector.
    private val backKeyEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private val systemBars = ThemedSystemBars(this)

    // The same instance the Compose tree gets from metroViewModel<ChipboxAppUiViewModel>(): both go
    // through ViewModelProvider on this activity's store with the Metro factory and the default key
    // (the class name), so this one only reads the shared theme choice, never a second copy.
    private val appUiViewModel: ChipboxAppUiViewModel by viewModels {
        (application as ChipboxApplication).appGraph.metroViewModelFactory
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Must run before super.onCreate so the platform splash (Theme.Chipbox.Starting)
        // is handed off to postSplashScreenTheme instead of leaving its window visible.
        installSplashScreen()
        systemBars.enable()
        super.onCreate(savedInstanceState)
        // Status/navigation bar icons follow the app's own theme setting, not just the system's.
        lifecycleScope.launch {
            appUiViewModel.themeMode.collect { systemBars.setDarkTheme(it.darkOverride) }
        }
        val appGraph = (application as ChipboxApplication).appGraph
        // Only a fresh launch applies the intent's link; a recreated Activity keeps the shell
        // state it saved instead of replaying the link on top of it. Reopening a finished Activity
        // from Recents delivers the original VIEW intent again with
        // FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY, so that is not a new link either.
        val fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromHistory) {
            offerDeepLink(intent, appGraph.appCapabilities)
        }
        setContent {
            val showListItemOverlay by appGraph.listItemOverlayProvider.showListItemOverlayFlow.collectAsState()
            ProvideChipboxText(
                stringProvider = appGraph.stringProvider,
                showListItemDebugOverlay = showListItemOverlay,
            ) {
                CompositionLocalProvider(
                    LocalMetroViewModelFactory provides appGraph.metroViewModelFactory,
                    LocalLogger provides appGraph.hatchet,
                    LocalFirstContentReporter provides firstContentReporter,
                ) {
                    ChipboxAppUi(
                        onOpenUrl = { url -> openUrl(url) },
                        onCopyToClipboard = { label, text -> copyToClipboard(label, text) },
                        backKeyEvents = backKeyEvents,
                        deepLinks = deepLinks,
                    )
                }
            }
        }
    }

    /**
     * `launchMode="singleTop"` makes a link tapped while this Activity is on top arrive here
     * instead of stacking a second shell; the intent's URI is decoded by the shared route codec.
     * Other intents still go through unchanged — a null or non-link URI leaves the shell alone.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        offerDeepLink(intent, (application as ChipboxApplication).appGraph.appCapabilities)
    }

    /** Offers the intent's launch link to the shell; a plain launcher intent has none. */
    private fun offerDeepLink(intent: Intent?, capabilities: AppCapabilities) {
        deepLinks.offer(intent?.dataString?.let { ChipboxDeepLink.targetFor(it, capabilities) }?.toShellTarget())
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // repeatCount == 0 → only the first event of a held key, so auto-repeat doesn't pop twice.
        if ((keyCode == KeyEvent.KEYCODE_ESCAPE || keyCode == KeyEvent.KEYCODE_DEL) &&
            event?.repeatCount == 0
        ) {
            backKeyEvents.tryEmit(Unit)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onStart() {
        super.onStart()
        // Bind to the playback service so it can promote itself to a started+foreground
        // state when playback begins. Without this, the service is never created, no
        // notification is posted, and playback dies with the activity.
        val token = SessionToken(this, ComponentName(this, ChipboxPlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        val hatchet = (application as ChipboxApplication).appGraph.hatchet
        future.addListener(
            {
                deliverController(
                    future = future,
                    onConnected = { controller = it },
                    onFailure = { error ->
                        hatchet.e("MediaController connection failed: ${error.stackTraceToString()}")
                    },
                )
            },
            MoreExecutors.directExecutor(),
        )
    }

    override fun onStop() {
        super.onStop()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller = null
    }

    private fun openUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, url.toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    private fun copyToClipboard(label: String, text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}

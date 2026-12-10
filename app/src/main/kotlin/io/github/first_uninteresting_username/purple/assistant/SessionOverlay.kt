package io.github.first_uninteresting_username.purple.assistant

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.first_uninteresting_username.purple.core.live.state.Presence
import io.github.first_uninteresting_username.purple.core.tools.ConfirmationDecision
import io.github.first_uninteresting_username.purple.feature.sheet.AssistantSheet
import io.github.first_uninteresting_username.purple.feature.sheet.SheetActions
import io.github.first_uninteresting_username.purple.session.SessionController

/** The sheet bound to the controller, anchored at the bottom; tapping above it dismisses. */
@Composable
fun SessionOverlay(controller: SessionController, onDismiss: () -> Unit, onOpenUrl: (String) -> Unit) {
    val ui by controller.ui.collectAsStateWithLifecycle()
    val input by controller.inputLevel.collectAsStateWithLifecycle()
    val output by controller.outputLevel.collectAsStateWithLifecycle()
    LaunchedEffect(ui.presence) { if (ui.presence == Presence.Hidden) onDismiss() }
    val context = androidx.compose.ui.platform.LocalContext.current
    val actions = remember(controller) {
        SheetActions(
            onMute = controller::setMuted,
            onTextMode = controller::setTextMode,
            onSendText = controller::sendTyped,
            onThinkHarder = controller::thinkHarder,
            onThinkingLevel = controller::setThinking,
            onShareScreen = { on -> (context.applicationContext as io.github.first_uninteresting_username.purple.PurpleApp).container.host.setScreenShare(on) },
            onProactiveVideo = controller::setProactiveVideo,
            onStopAgent = { (context.applicationContext as io.github.first_uninteresting_username.purple.PurpleApp).container.stopAgent() },
            onCamera = { on -> (context.applicationContext as io.github.first_uninteresting_username.purple.PurpleApp).container.host.setCamera(on) },
            onEnd = controller::end,
            onConfirm = { controller.resolveConfirmation(ConfirmationDecision.Approved) },
            onConfirmForSession = { controller.resolveConfirmation(ConfirmationDecision.ApprovedForSession) },
            onDecline = { controller.resolveConfirmation(ConfirmationDecision.Denied) },
            onRetry = controller::retry,
            onOpenSource = onOpenUrl,
            onDismissCard = controller::dismissCard,
            onTapShape = controller::tapShape,
        )
    }
    Box(
        Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AssistantSheet(
            state = ui,
            actions = actions,
            amplitude = { if (ui.presence == Presence.UserSpeaking) input else output },
            // Taps on the sheet itself must not reach the dismiss area behind it.
            // ime ∪ navigation bars: the text mode input stays above the keyboard.
            modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
            media = { m -> io.github.first_uninteresting_username.purple.core.vision.CameraPane(onFrame = controller::onVideoFrame, modifier = m) },
        )
    }
}

/** Sources open in a Custom Tab when the browser supports them (Vanadium does), else ACTION_VIEW. */
fun openUrl(context: Context, url: String) {
    val uri = Uri.parse(url)
    try {
        val tab = CustomTabsIntent.Builder().setShowTitle(true).build()
        tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        tab.launchUrl(context, uri)
    } catch (_: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
        }
    }
}

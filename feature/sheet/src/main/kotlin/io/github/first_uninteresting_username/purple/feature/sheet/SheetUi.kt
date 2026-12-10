@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package io.github.first_uninteresting_username.purple.feature.sheet

import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.first_uninteresting_username.purple.core.live.state.Presence

enum class Speaker { User, Model }

data class CaptionLine(val id: Long, val speaker: Speaker, val text: String)

data class SourceCard(val url: String, val title: String?, val domain: String)

/** Everything the sheet shows; built by the app from SessionState + transcript + sources. */
data class SheetUiState(
    val presence: Presence,
    val captions: List<CaptionLine> = emptyList(),
    /** "Reconnecting…", "Reconnected" etc. */
    val notice: String? = null,
    /** Short reason shown in the Error state, with Retry. */
    val error: String? = null,
    val sources: List<SourceCard> = emptyList(),
    /** Pending confirmation prompt ("Send message to Ana?"). */
    val confirmation: String? = null,
    val muted: Boolean = false,
    val cameraOn: Boolean = false,
    val sharingScreen: Boolean = false,
    val thinkingHarder: Boolean = false,
    /** What the thinking toggle shows: the level in effect ("Fast", "Think: low"…). */
    val thinkingLabel: String = "Fast",
    /** The model can think harder than the current default (else the toggle is disabled). */
    val thinkingAvailable: Boolean = true,
    /** Running cost of this conversation ("$0.004 this conversation"); null = not shown. */
    val cost: String? = null,
    /** A longer text the model summarizes aloud (e.g. a T3 Code thread's latest reply). */
    val card: TextCard? = null,
    /** Proactive Video on (only offered while the camera or screen is shared). */
    val proactiveVideo: Boolean = false,
    /** Screen pixel the phone-control agent is acting on; the presence drifts toward it. */
    val actingTarget: Pair<Int, Int>? = null,
    /** Phone control was used: always show its Stop button (PLAN.md "Global stop always visible"). */
    val showAgentStop: Boolean = false,
)

data class TextCard(val title: String, val text: String)

data class SheetActions(
    val onMute: (Boolean) -> Unit = {},
    val onCamera: (Boolean) -> Unit = {},
    val onShareScreen: (Boolean) -> Unit = {},
    val onThinkHarder: (Boolean) -> Unit = {},
    val onEnd: () -> Unit = {},
    val onConfirm: () -> Unit = {},
    val onConfirmForSession: () -> Unit = {},
    val onDecline: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onOpenSource: (String) -> Unit = {},
    val onDismissCard: () -> Unit = {},
    val onProactiveVideo: (Boolean) -> Unit = {},
    val onStopAgent: () -> Unit = {},
    /** Tap the shape to interrupt the model. */
    val onTapShape: () -> Unit = {},
)

/** Number of caption lines kept visible; older lines fade upwards. */
const val VISIBLE_CAPTIONS = 3

@Composable
fun AssistantSheet(
    state: SheetUiState,
    actions: SheetActions,
    amplitude: () -> Float,
    modifier: Modifier = Modifier,
    reducedMotion: Boolean = rememberReducedMotion(),
    /** Camera viewfinder / screen-share view, shown while [SheetUiState.cameraOn]. */
    media: (@Composable (Modifier) -> Unit)? = null,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.padding(horizontal = 16.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.cameraOn && media != null) {
                media(Modifier.fillMaxWidth().fillMaxHeight(0.55f).clip(RoundedCornerShape(20.dp)))
            }
            if (state.showAgentStop || state.presence == Presence.Acting) {
                androidx.compose.material3.Button(
                    onClick = actions.onStopAgent,
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Text("Stop phone control") }
            }
            PresenceShape(
                size = if (state.cameraOn && media != null) 72.dp else 160.dp,
                presence = state.presence,
                amplitude = amplitude,
                reducedMotion = reducedMotion,
                modifier = Modifier.driftToward(state.actingTarget).clickable(onClickLabel = "Interrupt", onClick = actions.onTapShape),
            )
            state.notice?.let {
                Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            if (state.presence == Presence.Error) ErrorPanel(state.error ?: "Something went wrong", actions.onRetry)
            Captions(state.captions)
            state.confirmation?.let { ConfirmChip(it, actions) }
            SourceCards(state.sources, actions.onOpenSource)
            state.card?.let { ReplyCard(it, actions.onDismissCard) }
            if (state.cameraOn || state.sharingScreen) {
                androidx.compose.material3.FilterChip(
                    selected = state.proactiveVideo,
                    onClick = { actions.onProactiveVideo(!state.proactiveVideo) },
                    label = { Text("Proactive video") },
                )
            }
            SheetToolbar(state, actions)
            state.cost?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Acting: nudge the shape toward where the agent works (up to 24 dp, screen-relative). */
@Composable
private fun Modifier.driftToward(target: Pair<Int, Int>?): Modifier {
    val metrics = androidx.compose.ui.platform.LocalContext.current.resources.displayMetrics
    val dx by androidx.compose.animation.core.animateFloatAsState(
        target?.let { ((it.first.toFloat() / metrics.widthPixels) - 0.5f) * 2f } ?: 0f, label = "driftX",
    )
    val dy by androidx.compose.animation.core.animateFloatAsState(
        target?.let { ((it.second.toFloat() / metrics.heightPixels) - 0.5f) * 2f } ?: 0f, label = "driftY",
    )
    return this.then(Modifier.offset(x = (dx.coerceIn(-1f, 1f) * 24).dp, y = (dy.coerceIn(-1f, 1f) * 24).dp))
}

/** Full text the model only summarizes aloud; scrolls, dismissible. */
@Composable
fun ReplyCard(card: TextCard, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    androidx.compose.material3.OutlinedCard(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
                Text(card.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Close") }
            }
            Text(
                card.text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
            )
        }
    }
}

@Composable
fun Captions(lines: List<CaptionLine>, modifier: Modifier = Modifier) {
    val visible = lines.takeLast(VISIBLE_CAPTIONS)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        visible.forEachIndexed { i, line ->
            val age = visible.size - 1 - i // 0 = newest
            Text(
                text = line.text,
                style = MaterialTheme.typography.bodyLarge,
                color = if (line.speaker == Speaker.User) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                textAlign = if (line.speaker == Speaker.User) TextAlign.End else TextAlign.Start,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().alpha(1f - 0.3f * age),
            )
        }
    }
}

@Composable
fun SourceCards(sources: List<SourceCard>, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = sources.isNotEmpty(),
        enter = slideInVertically { it / 2 } + fadeIn(),
        exit = slideOutVertically { it / 2 } + fadeOut(),
        modifier = modifier,
    ) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
            items(sources, key = { it.url }) { s ->
                ElevatedCard(onClick = { onOpen(s.url) }, modifier = Modifier.width(180.dp).height(84.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(s.title ?: s.domain, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(s.domain, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
fun ConfirmChip(summary: String, actions: SheetActions, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(summary, style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = actions.onConfirm) { Text("Confirm") }
                FilledTonalButton(onClick = actions.onDecline) { Text("Cancel") }
                TextButton(onClick = actions.onConfirmForSession) { Text("Don't ask again") }
            }
        }
    }
}

@Composable
private fun ErrorPanel(reason: String, onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(reason, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f, fill = false))
        Button(onClick = onRetry) { Text("Retry") }
    }
}

@Composable
fun SheetToolbar(state: SheetUiState, actions: SheetActions, modifier: Modifier = Modifier) {
    HorizontalFloatingToolbar(expanded = true, modifier = modifier) {
        Toggle(state.muted, actions.onMute, if (state.muted) SheetIcons.MicOff else SheetIcons.Mic, if (state.muted) "Unmute" else "Mute")
        Toggle(state.cameraOn, actions.onCamera, SheetIcons.Camera, "Camera")
        Toggle(state.sharingScreen, actions.onShareScreen, SheetIcons.Screen, "Share screen")
        ThinkToggle(state, actions.onThinkHarder)
        IconButton(onClick = actions.onEnd) { Icon(SheetIcons.End, contentDescription = "End") }
    }
}

/** Thinking toggle: filled when on, always labelled with the level in effect. */
@Composable
private fun ThinkToggle(state: SheetUiState, onChange: (Boolean) -> Unit) {
    androidx.compose.material3.ToggleButton(
        checked = state.thinkingHarder,
        onCheckedChange = onChange,
        enabled = state.thinkingAvailable || state.thinkingHarder,
        modifier = Modifier.semantics { stateDescription = state.thinkingLabel },
    ) {
        Icon(if (state.thinkingHarder) SheetIcons.Think else SheetIcons.ThinkOutline, contentDescription = "Think harder")
        androidx.compose.foundation.layout.Spacer(Modifier.width(6.dp))
        Text(state.thinkingLabel, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
private fun Toggle(checked: Boolean, onChange: (Boolean) -> Unit, icon: ImageVector, label: String) {
    // Filled when on, so "on" is visible at a glance (a plain icon toggle only tints the icon).
    androidx.compose.material3.FilledIconToggleButton(
        checked = checked,
        onCheckedChange = onChange,
        colors = androidx.compose.material3.IconButtonDefaults.filledIconToggleButtonColors(
            containerColor = androidx.compose.ui.graphics.Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            checkedContainerColor = MaterialTheme.colorScheme.primary,
            checkedContentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    ) { Icon(icon, contentDescription = label) }
}

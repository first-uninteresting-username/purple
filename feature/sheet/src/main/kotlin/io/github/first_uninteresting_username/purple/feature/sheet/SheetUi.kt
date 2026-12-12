@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package io.github.first_uninteresting_username.purple.feature.sheet

import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.ScrollState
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.first_uninteresting_username.purple.core.live.session.ThinkingLevel
import io.github.first_uninteresting_username.purple.core.live.state.Presence

enum class Speaker { User, Model }

/** [formatted] = a `show_formatted` card: [text] is markdown, rendered in text mode. */
data class CaptionLine(val id: Long, val speaker: Speaker, val text: String, val formatted: Boolean = false)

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
    /** Text mode: type instead of talking, replies are read (the mic toggle is hidden). */
    val textMode: Boolean = false,
    val cameraOn: Boolean = false,
    val sharingScreen: Boolean = false,
    /** A level other than the configured default is in effect: the thinking button shows filled. */
    val thinkingHarder: Boolean = false,
    /** What the thinking button shows: the level in effect ("Fast", "Think: low"…). */
    val thinkingLabel: String = "Fast",
    /** Tapping the thinking button changes something (else it is disabled). */
    val thinkingAvailable: Boolean = true,
    /** The split button's menu: levels the model supports; empty = no menu. */
    val thinkingChoices: List<ThinkingChoice> = emptyList(),
    /** The thinking button is shown (hidden while text mode runs on the sub-agent's model, which has no levels). */
    val showThinking: Boolean = true,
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

data class ThinkingChoice(val level: ThinkingLevel, val label: String, val selected: Boolean)

data class SheetActions(
    val onMute: (Boolean) -> Unit = {},
    val onTextMode: (Boolean) -> Unit = {},
    /** A message typed in text mode. */
    val onSendText: (String) -> Unit = {},
    val onCamera: (Boolean) -> Unit = {},
    val onShareScreen: (Boolean) -> Unit = {},
    /** Thinking split button, main part: one level above the default, or back to it. */
    val onThinkHarder: () -> Unit = {},
    /** Thinking split button, menu: a level picked directly. */
    val onThinkingLevel: (ThinkingLevel) -> Unit = {},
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
        androidx.compose.foundation.layout.Box {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp),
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
                    size = if ((state.cameraOn && media != null) || state.textMode) 72.dp else 160.dp,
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
                if (state.textMode) Conversation(state.captions) else Captions(state.captions)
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
                if (state.textMode) MessageInput(actions.onSendText)
                SheetToolbar(state, actions)
                state.cost?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // Text mode switch lives in the corner so the toolbar keeps room for the Think label.
            IconButton(
                onClick = { actions.onTextMode(!state.textMode) },
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
            ) {
                Icon(
                    if (state.textMode) SheetIcons.Mic else SheetIcons.Keyboard,
                    contentDescription = if (state.textMode) "Talk" else "Type",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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

/**
 * Voice mode: the whole conversation in a short scrollable strip, newest at the bottom. Older
 * lines fade; scrolling up reads back, and the strip follows new lines again once at the end.
 */
@Composable
fun Captions(lines: List<CaptionLine>, modifier: Modifier = Modifier) {
    val scroll = rememberFollowingScroll()
    Column(
        modifier.fillMaxWidth().heightIn(max = CAPTIONS_MAX_HEIGHT).testTag("captions").verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        lines.forEachIndexed { i, line ->
            val age = lines.size - 1 - i // 0 = newest
            Text(
                text = line.text,
                style = MaterialTheme.typography.bodyLarge,
                color = if (line.speaker == Speaker.User) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                textAlign = if (line.speaker == Speaker.User) TextAlign.End else TextAlign.Start,
                modifier = Modifier.fillMaxWidth().alpha((1f - 0.3f * age).coerceAtLeast(0.4f)),
            )
        }
    }
}

/**
 * Scroll state that stays at the newest line while the user is there, and leaves them alone once
 * they've scrolled up to read back (until they scroll to the end again).
 */
@Composable
private fun rememberFollowingScroll(): ScrollState {
    val scroll = rememberScrollState()
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(scroll) {
        // Only when a scroll ends: before the first layout maxValue is Int.MAX_VALUE.
        snapshotFlow { scroll.isScrollInProgress }.drop(1).filter { !it }.collect {
            follow = scroll.value >= scroll.maxValue - FOLLOW_SLOP_PX
        }
    }
    // Driven by layout (maxValue), not by the text: the first pass and every new line land after
    // measuring, so the newest line is really in view.
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.maxValue }.filter { it != Int.MAX_VALUE }.collect { max ->
            if (follow) {
                // A drag in progress outranks this scroll and cancels it; the user wins.
                try { scroll.scrollTo(max) } catch (e: CancellationException) { currentCoroutineContext().ensureActive() }
            }
        }
    }
    return scroll
}

private const val FOLLOW_SLOP_PX = 24
/** About four caption lines. */
private val CAPTIONS_MAX_HEIGHT = 120.dp

/** Text mode: the whole conversation, full lines, scrolled to the newest; text can be selected. */
@Composable
fun Conversation(lines: List<CaptionLine>, modifier: Modifier = Modifier) {
    val scroll = rememberFollowingScroll()
    SelectionContainer(modifier.fillMaxWidth().heightIn(max = 320.dp)) {
        Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            lines.forEach { line ->
                val user = line.speaker == Speaker.User
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (user) Arrangement.End else Arrangement.Start) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = if (user) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = if (user) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        // Cards (tables, code) get the full width; spoken lines stay bubbles.
                        modifier = if (line.formatted) Modifier.fillMaxWidth() else Modifier.widthIn(max = 320.dp),
                    ) {
                        val inner = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        if (line.formatted) FormattedText(line.text, inner)
                        else Text(line.text, style = MaterialTheme.typography.bodyLarge, modifier = inner)
                    }
                }
            }
        }
    }
}

/** Text mode input: focused (keyboard up) when shown; Send on the keyboard or the button. */
@Composable
fun MessageInput(onSend: (String) -> Unit, modifier: Modifier = Modifier) {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val send = {
        if (text.isNotBlank()) {
            onSend(text)
            text = ""
        }
    }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { Text("Message Purple") },
            maxLines = 4,
            shape = RoundedCornerShape(24.dp),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
            modifier = Modifier.weight(1f).focusRequester(focus),
        )
        FilledIconButton(onClick = send, enabled = text.isNotBlank()) { Icon(SheetIcons.Send, contentDescription = "Send") }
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
        if (!state.textMode) {
            Toggle(state.muted, actions.onMute, if (state.muted) SheetIcons.MicOff else SheetIcons.Mic, if (state.muted) "Unmute" else "Mute")
        }
        Toggle(state.cameraOn, actions.onCamera, SheetIcons.Camera, "Camera")
        Toggle(state.sharingScreen, actions.onShareScreen, SheetIcons.Screen, "Share screen")
        if (state.showThinking) ThinkSplitButton(state, actions)
        IconButton(onClick = actions.onEnd) { Icon(SheetIcons.End, contentDescription = "End") }
    }
}

/**
 * Thinking split button: the main part toggles one level above the default (filled while a level
 * other than the default is in effect, labelled with the level); the arrow opens a menu of levels.
 */
@Composable
private fun ThinkSplitButton(state: SheetUiState, actions: SheetActions) {
    var menuOpen by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val colors = if (state.thinkingHarder) {
        androidx.compose.material3.ButtonDefaults.buttonColors()
    } else {
        androidx.compose.material3.ButtonDefaults.buttonColors(
            containerColor = androidx.compose.ui.graphics.Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    val main = @Composable {
        androidx.compose.material3.SplitButtonDefaults.LeadingButton(
            onClick = actions.onThinkHarder,
            enabled = state.thinkingAvailable || state.thinkingHarder,
            colors = colors,
            elevation = null,
            modifier = Modifier.semantics { stateDescription = state.thinkingLabel },
        ) {
            Icon(if (state.thinkingHarder) SheetIcons.Think else SheetIcons.ThinkOutline, contentDescription = "Think harder")
            androidx.compose.foundation.layout.Spacer(Modifier.width(6.dp))
            Text(state.thinkingLabel, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
    if (state.thinkingChoices.isEmpty()) {
        main()
        return
    }
    androidx.compose.foundation.layout.Box {
        androidx.compose.material3.SplitButtonLayout(
            leadingButton = main,
            trailingButton = {
                androidx.compose.material3.SplitButtonDefaults.TrailingButton(
                    checked = menuOpen,
                    onCheckedChange = { menuOpen = it },
                    colors = colors,
                    elevation = null,
                    modifier = Modifier.semantics { stateDescription = if (menuOpen) "Expanded" else "Collapsed" },
                ) {
                    Icon(SheetIcons.ArrowDropDown, contentDescription = "Choose thinking level")
                }
            },
        )
        androidx.compose.material3.DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            state.thinkingChoices.forEach { choice ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(choice.label) },
                    onClick = { menuOpen = false; actions.onThinkingLevel(choice.level) },
                    trailingIcon = if (choice.selected) ({ Icon(SheetIcons.Check, contentDescription = "Selected") }) else null,
                )
            }
        }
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

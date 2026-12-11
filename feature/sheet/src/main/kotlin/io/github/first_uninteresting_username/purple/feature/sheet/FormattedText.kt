package io.github.first_uninteresting_username.purple.feature.sheet

import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.first_uninteresting_username.purple.core.live.text.Markdown
import io.github.first_uninteresting_username.purple.core.live.text.Markdown.Block

/** A `show_formatted` card's markdown, laid out with the sheet's type scale (no links opened). */
@Composable
fun FormattedText(markdown: String, modifier: Modifier = Modifier) {
    val blocks = remember(markdown) { Markdown.parse(markdown) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { FormattedBlock(it) }
    }
}

@Composable
private fun FormattedBlock(block: Block) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    when (block) {
        is Block.Heading -> Text(
            spans(block.spans, colors.primary),
            style = when (block.level) { 1 -> type.titleLarge; 2 -> type.titleMedium; else -> type.titleSmall },
        )
        is Block.Paragraph -> Text(spans(block.spans, colors.primary), style = type.bodyLarge)
        is Block.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
            Surface(color = colors.outlineVariant, modifier = Modifier.width(3.dp).fillMaxHeight()) {}
            Text(spans(block.spans, colors.primary), style = type.bodyLarge, fontStyle = FontStyle.Italic, modifier = Modifier.padding(start = 10.dp))
        }
        is Block.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            block.items.forEach { item ->
                Row(Modifier.padding(start = (16 * item.depth).dp)) {
                    Text(
                        item.number?.let { "$it." } ?: if (item.depth == 0) "•" else "◦",
                        style = type.bodyLarge,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.width(if (item.number != null) 28.dp else 18.dp),
                    )
                    Text(spans(item.spans, colors.primary), style = type.bodyLarge)
                }
            }
        }
        is Block.Code -> Surface(shape = RoundedCornerShape(12.dp), color = colors.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
            Text(
                block.text,
                style = type.bodyMedium.merge(TextStyle(fontFamily = FontFamily.Monospace)),
                softWrap = false,
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(12.dp),
            )
        }
        is Block.Table -> Column(
            Modifier.fillMaxWidth().border(1.dp, colors.outlineVariant, RoundedCornerShape(8.dp)),
        ) {
            TableRow(block.header, header = true)
            block.rows.forEach { row ->
                HorizontalDivider(color = colors.outlineVariant)
                TableRow(row, header = false)
            }
        }
        Block.Rule -> HorizontalDivider(color = colors.outlineVariant)
    }
}

@Composable
private fun TableRow(cells: List<List<Markdown.Span>>, header: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        cells.forEach { cell ->
            Text(
                spans(cell, MaterialTheme.colorScheme.primary),
                style = if (header) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}

private fun spans(spans: List<Markdown.Span>, link: Color): AnnotatedString = buildAnnotatedString {
    spans.forEach { s ->
        withStyle(
            SpanStyle(
                fontWeight = if (s.bold) FontWeight.SemiBold else null,
                fontStyle = if (s.italic) FontStyle.Italic else null,
                fontFamily = if (s.code) FontFamily.Monospace else null,
                background = if (s.code) link.copy(alpha = 0.10f) else Color.Unspecified,
                color = if (s.link != null) link else Color.Unspecified,
                textDecoration = if (s.link != null) TextDecoration.Underline else null,
            ),
        ) { append(s.text) }
    }
}

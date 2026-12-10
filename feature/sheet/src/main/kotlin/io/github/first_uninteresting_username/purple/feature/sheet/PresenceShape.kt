@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package io.github.first_uninteresting_username.purple.feature.sheet

import android.provider.Settings
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import io.github.first_uninteresting_username.purple.core.live.state.Presence
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

fun PresenceShapeName.polygon(): RoundedPolygon = when (this) {
    PresenceShapeName.Circle -> MaterialShapes.Circle
    PresenceShapeName.Cookie9Sided -> MaterialShapes.Cookie9Sided
    PresenceShapeName.SoftBurst -> MaterialShapes.SoftBurst
    PresenceShapeName.Clover4Leaf -> MaterialShapes.Clover4Leaf
    PresenceShapeName.Cookie12Sided -> MaterialShapes.Cookie12Sided
    PresenceShapeName.Sunny -> MaterialShapes.Sunny
    PresenceShapeName.Pill -> MaterialShapes.Pill
    PresenceShapeName.Gem -> MaterialShapes.Gem
    PresenceShapeName.Square -> MaterialShapes.Square
}

@Composable
fun ColorRole.color(): Color = when (this) {
    ColorRole.Outline -> MaterialTheme.colorScheme.outline
    ColorRole.Primary -> MaterialTheme.colorScheme.primary
    ColorRole.Secondary -> MaterialTheme.colorScheme.secondary
    ColorRole.Tertiary -> MaterialTheme.colorScheme.tertiary
    ColorRole.Error -> MaterialTheme.colorScheme.error
}

/** System "Remove animations" (animator duration scale 0). */
@Composable
fun rememberReducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return remember(resolver) { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/**
 * The large presence shape: morphs between MaterialShapes per state with an expressive spring,
 * rotates/breathes per [PresenceMotion], and reacts subtly to [amplitude] (0..1, smoothed ~80 ms).
 * With [reducedMotion] it cross-fades between still shapes and ignores amplitude.
 */
@Composable
fun PresenceShape(
    presence: Presence,
    amplitude: () -> Float,
    modifier: Modifier = Modifier,
    size: Dp = 160.dp,
    reducedMotion: Boolean = rememberReducedMotion(),
) {
    val spec = PresenceSpec.of(presence) ?: return
    val color by animateColorAsState(spec.color.color(), label = "presenceColor")
    val label = presence.name
    if (reducedMotion) {
        Crossfade(targetState = spec, label = "presenceFade", modifier = modifier.semantics { contentDescription = label }) { s ->
            val unit = remember(s.shape) { s.shape.polygon().unitPath() }
            Canvas(Modifier.size(size)) { drawPolygonPath(unit, if (s.outlined) Color.Transparent else color, if (s.outlined) color else null) }
        }
        return
    }

    var from by remember { mutableStateOf(spec.shape.polygon()) }
    var to by remember { mutableStateOf(spec.shape.polygon()) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(spec.shape) {
        val target = spec.shape.polygon()
        if (target == to) return@LaunchedEffect
        from = to
        to = target
        progress.snapTo(0f)
        progress.animateTo(1f, spring(dampingRatio = PresenceMotionSpec.MORPH_DAMPING, stiffness = PresenceMotionSpec.MORPH_STIFFNESS))
    }
    val morph = remember(from, to) { Morph(from, to) }

    val smoothed by animateFloatAsState(
        targetValue = if (spec.reactsToVoice) amplitude().coerceIn(0f, 1f) else 0f,
        animationSpec = tween(PresenceMotionSpec.AMPLITUDE_SMOOTHING_MS),
        label = "amplitude",
    )
    var angle by remember { mutableFloatStateOf(0f) }
    var clockMs by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(spec.motion) {
        var last = -1L
        while (true) {
            withInfiniteAnimationFrameMillis { now ->
                if (last >= 0) {
                    val dt = (now - last) / 1000f
                    val speed = PresenceMotionSpec.rotationDegPerSec(spec.motion) * (1f + PresenceMotionSpec.VOICE_ROTATION_BOOST * smoothed)
                    angle = (angle + speed * dt) % 360f
                    clockMs += now - last
                }
                last = now
            }
        }
    }
    val (breatheAmp, breathePeriod) = PresenceMotionSpec.breathe(spec.motion)
    val path = remember { Path() }
    val wavy = remember { Path() }
    Box(modifier.semantics { contentDescription = label }) {
        Canvas(Modifier.size(size)) {
            val breathe = if (breathePeriod > 0) 1f + breatheAmp * sin(2 * PI * clockMs / breathePeriod).toFloat() else 1f
            val s = breathe * PresenceMotionSpec.voiceScale(smoothed) * 0.86f
            morph.toPath(progress.value, path)
            val wave = PresenceMotionSpec.wave(spec.motion)
            val drawn = if (wave != null) wavyPath(path, wave, clockMs / 1000f * wave.speedRadPerSec, wavy) else path
            scale(s) {
                rotate(angle) {
                    drawPolygonPath(drawn, if (spec.outlined) Color.Transparent else color, if (spec.outlined) color else null, unit = true)
                }
            }
            if (spec.motion == PresenceMotion.RotateWithOrbit) drawOrbit(angle, color)
        }
    }
}

private val measure = PathMeasure()

/** [src] (unit space) resampled with a radial wave at [phase] into [out]. */
private fun wavyPath(src: Path, wave: PresenceMotionSpec.Wave, phase: Float, out: Path): Path {
    out.reset()
    measure.setPath(src, forceClosed = true)
    val length = measure.length
    if (length <= 0f) return src
    for (i in 0..WAVE_SAMPLES) {
        val p = measure.getPosition(length * i / WAVE_SAMPLES)
        val (x, y) = PresenceMotionSpec.wavy(p.x, p.y, phase, wave)
        if (i == 0) out.moveTo(x, y) else out.lineTo(x, y)
    }
    out.close()
    return out
}

private const val WAVE_SAMPLES = 240

private fun RoundedPolygon.unitPath(): Path = Morph(this, this).toPath(1f)

/** Draws a path given in unit coordinates (0..1) scaled to the canvas. */
private fun DrawScope.drawPolygonPath(unitPath: Path, fill: Color, stroke: Color?, unit: Boolean = true) {
    val p = Path().apply { addPath(unitPath) }
    if (unit) p.transform(Matrix().apply { scale(size.width, size.height) })
    if (fill != Color.Transparent) drawPath(p, fill)
    if (stroke != null) drawPath(p, stroke, style = Stroke(width = 6.dp.toPx()))
}

/** Three source dots orbiting the shape while searching. */
private fun DrawScope.drawOrbit(angle: Float, color: Color) {
    val r = size.minDimension / 2f
    repeat(3) { i ->
        val a = Math.toRadians((angle * 2f + i * 120f).toDouble())
        drawCircle(color, radius = 5.dp.toPx(), center = center + Offset((cos(a) * r).toFloat(), (sin(a) * r).toFloat()))
    }
}

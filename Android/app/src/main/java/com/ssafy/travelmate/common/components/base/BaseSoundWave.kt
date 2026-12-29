package com.ssafy.travelmate.common.components.base

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

private const val PERIOD_MS = 4000
private const val STEPS = 60
private const val BARS = 5

/** 봉우리 개수, 흐르는 방향과 빠르기, 가장 높은 곳의 높이, 진하기 */
internal data class Ribbon(val peaks: Float, val speed: Int, val height: Float, val strength: Float)

internal val RIBBONS = listOf(
    Ribbon(peaks = 3f, speed = 1, height = 1f, strength = 0.30f),
    Ribbon(peaks = 4f, speed = -1, height = 0.8f, strength = 0.38f),
    Ribbon(peaks = 5f, speed = 2, height = 0.5f, strength = 0.5f)
)

@Composable
private fun wavePhase(): State<Float> = rememberInfiniteTransition(label = "sound_wave").animateFloat(
    initialValue = 0f,
    targetValue = 2 * PI.toFloat(),
    animationSpec = infiniteRepeatable(tween(PERIOD_MS, easing = LinearEasing)),
    label = "sound_wave_phase"
)

/** 듣는 중임을 알리는 빛나는 음파. 실제 소리 크기가 아니라 정해진 모양으로 흐른다. */
@Composable
internal fun BaseSoundWave(modifier: Modifier = Modifier) {
    val phase = wavePhase()
    Box(modifier.testTag("sound_wave")) {
        // 같은 음파를 흐리게 한 번 더 깔아 빛이 번지게 한다. 안드로이드 11 이하에서는 흐림 없이 겹쳐 보인다.
        Wave(phase, Modifier.fillMaxSize().blur(14.dp, BlurredEdgeTreatment.Unbounded))
        Wave(phase, Modifier.fillMaxSize())
    }
}

@Composable
private fun Wave(phase: State<Float>, modifier: Modifier) {
    Canvas(modifier) {
        val middle = size.height / 2
        fun colors(strength: Float) = Brush.horizontalGradient(ChatStyle.aurora.map { it.copy(alpha = it.alpha * strength) })
        RIBBONS.forEach { ribbon ->
            val path = Path()
            fun point(step: Int, side: Int) {
                val place = step / STEPS.toFloat()
                path.lineTo(size.width * place, middle + side * middle * ribbonHeight(ribbon, place, phase.value))
            }
            path.moveTo(0f, middle)
            for (step in 0..STEPS) point(step, -1)
            for (step in STEPS downTo 0) point(step, 1)
            path.close()
            drawPath(path, colors(ribbon.strength))
        }
        drawLine(colors(0.9f), Offset(0f, middle), Offset(size.width, middle), 1.5.dp.toPx())
    }
}

/** 양 끝은 0이고 결과는 늘 0과 1 사이다. */
internal fun ribbonHeight(ribbon: Ribbon, place: Float, phase: Float): Float {
    val edge = sin(place * PI.toFloat())
    val peak = sin(place * PI.toFloat() * ribbon.peaks + phase * ribbon.speed)
    return (edge * peak * peak * ribbon.height).coerceIn(0f, 1f)
}

/** 글자 옆에 두는 작은 음파 */
@Composable
internal fun BaseSoundBars(color: Color) {
    val phase = wavePhase()
    Canvas(Modifier.size(width = 18.dp, height = 14.dp)) {
        val step = size.width / BARS
        repeat(BARS) { index ->
            val half = size.height / 2 * (0.6f + 0.3f * sin(phase.value * 4 + index * 1.3f))
            val x = step * (index + 0.5f)
            drawLine(color, Offset(x, size.height / 2 - half), Offset(x, size.height / 2 + half), step * 0.5f, StrokeCap.Round)
        }
    }
}

@Preview
@Composable
private fun SoundWavePreview() {
    BaseSoundWave(Modifier.fillMaxWidth().height(72.dp))
}

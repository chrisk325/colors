package app.colors.tuner.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.colors.tuner.R
import app.colors.tuner.data.EffectKind
import app.colors.tuner.data.Effects
import kotlin.math.roundToInt

val CardShape = RoundedCornerShape(28.dp)

/** Clear focus ring for remotes and keyboards; Material's own focus tint is too faint at 3 metres. */
fun Modifier.focusRing(shape: Shape = CardShape): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val grow by animateFloatAsState(if (focused && LocalTv.current) 1.02f else 1f, label = "focus")
    onFocusChanged { focused = it.hasFocus }
        .scale(grow)
        .then(if (focused && LocalTv.current) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
}

@Composable
fun Section(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = CardShape, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
fun Body(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color)

@DrawableRes
fun EffectKind.icon(): Int = when (this) {
    EffectKind.Hdr -> R.drawable.ic_hdr
    EffectKind.Contrast -> R.drawable.ic_contrast
    EffectKind.Saturation -> R.drawable.ic_saturation
    EffectKind.Brightness -> R.drawable.ic_brightness
    EffectKind.Sharpness -> R.drawable.ic_sharpness
}

@Composable
fun EffectSliders(effects: Effects, onChange: (Effects) -> Unit) {
    val current by rememberUpdatedState(effects)
    Column(verticalArrangement = Arrangement.spacedBy(if (LocalTv.current) 2.dp else 6.dp)) {
        EffectKind.entries.forEach { kind ->
            EffectSlider(kind, effects[kind]) { onChange(current.with(kind, it)) }
        }
    }
}

/**
 * Touch: a Material slider. Remote: the whole row takes focus, left and right change the value
 * and OK resets it.
 */
@Composable
private fun EffectSlider(kind: EffectKind, value: Int, onChange: (Int) -> Unit) {
    val tv = LocalTv.current
    val shape = RoundedCornerShape(20.dp)
    val remote = if (!tv) Modifier else Modifier
        .focusRing(shape)
        .onKeyEvent { event ->
            val step = when (event.key) {
                Key.DirectionLeft -> -5
                Key.DirectionRight -> 5
                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> 0
                else -> return@onKeyEvent false
            }
            if (event.type == KeyEventType.KeyDown) {
                onChange(if (step == 0) 0 else (value + step).coerceIn(kind.min, kind.max))
            }
            true
        }
        .semantics {
            contentDescription = kind.label
            stateDescription = signed(value)
            progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), kind.min.toFloat()..kind.max.toFloat())
        }
        .focusable()
        .padding(horizontal = 12.dp, vertical = 2.dp)

    Column(remote.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(kind.icon()), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Text(kind.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            if (tv) {
                Text(signed(value), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(vertical = 4.dp))
            } else {
                TextButton(onClick = { onChange(0) }, enabled = value != 0) { Text(signed(value)) }
            }
        }
        val slider = remember(kind) {
            SliderState(value.toFloat(), trackRange = kind.min.toFloat()..kind.max.toFloat())
        }
        slider.value = value.toFloat()
        Slider(
            state = slider,
            onValueChange = { onChange(snap(it)) },
            modifier = Modifier
                .focusProperties { canFocus = !tv }
                .semantics { contentDescription = kind.label },
            track = { if (kind.min < 0) SliderDefaults.CenteredTrack(it) else SliderDefaults.Track(it) },
        )
    }
}

/** A light detent at zero makes "no change" easy to hit with a finger. */
private fun snap(v: Float): Int = v.roundToInt().let { if (it in -3..3) 0 else it }

private fun signed(v: Int) = if (v > 0) "+$v" else "$v"

@Composable
fun <T> Choices(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { option ->
            ToggleButton(
                checked = option == selected,
                onCheckedChange = { onSelect(option) },
                modifier = Modifier.focusRing(RoundedCornerShape(50)),
            ) { Text(label(option)) }
        }
    }
}

@Composable
fun SwitchRow(title: String, summary: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .focusRing(shape)
            .clickable(remember { MutableInteractionSource() }, null) { onChange(!checked) }
            .padding(vertical = 6.dp, horizontal = if (LocalTv.current) 12.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Body(summary)
        }
        Switch(checked, onCheckedChange = null)
    }
}

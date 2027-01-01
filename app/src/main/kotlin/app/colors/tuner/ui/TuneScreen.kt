package app.colors.tuner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.colors.tuner.data.Config
import app.colors.tuner.data.Effects
import app.colors.tuner.data.Method
import app.colors.tuner.data.Preset
import app.colors.tuner.data.Processor
import app.colors.tuner.data.Settings
import app.colors.tuner.engine.Active
import app.colors.tuner.engine.EngineState
import app.colors.tuner.service.Device
import app.colors.tuner.service.EffectService
import app.colors.tuner.service.Startup

@Composable
fun TuneScreen(openSetup: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { Settings.get(context) }
    val config by settings.config.collectAsState()
    val state by EngineState.flow.collectAsState()
    val onEffects: (Effects) -> Unit = { e -> settings.update { it.copy(effects = e) } }

    val toggle = {
        when {
            state.running -> EffectService.stop(context)
            // Only the root method can do without an overlay window.
            config.method != Method.Root && Device.overlayHost(context) == null -> openSetup()
            else -> Startup.start(context)
        }
    }

    // While the filter is on, the whole screen (this picture included) already shows the result.
    val onScreen = state.running && state.active != Active.Idle
    val shown = if (onScreen) Effects.NEUTRAL else config.effects

    if (LocalTv.current) {
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(
                Modifier.weight(0.85f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PowerCard(state, Modifier.focusRequester(first), toggle)
                EffectPreview(shown, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(CardShape))
                Notices(state, openSetup)
            }
            Column(
                Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Presets(config.effects, onEffects)
                Section { EffectSliders(config.effects, onEffects) }
                ProcessorSwitch(config, settings)
                Body("Left and right change a value, OK resets it.")
            }
        }
    } else {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            EffectPreview(shown, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(CardShape))
            PowerCard(state, Modifier, toggle)
            Notices(state, openSetup)
            Presets(config.effects, onEffects)
            Section { EffectSliders(config.effects, onEffects) }
            ProcessorSwitch(config, settings)
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** CPU or GPU, within reach of the sliders so that the two can be compared on a running video. */
@Composable
private fun ProcessorSwitch(config: Config, settings: Settings) = Section("Run effects on") {
    Choices(Processor.entries, config.processor, { it.label }) { p -> settings.update { it.copy(processor = p) } }
}

@Composable
private fun Presets(effects: Effects, onEffects: (Effects) -> Unit) =
    Choices(Preset.entries, Preset.entries.firstOrNull { it.effects == effects }, { it?.label.orEmpty() }) {
        if (it != null) onEffects(it.effects)
    }

@Composable
private fun PowerCard(state: EngineState, modifier: Modifier, onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onToggle,
        shape = CardShape,
        color = if (state.running) colors.primaryContainer else colors.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth().focusRing(),
    ) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (state.running) "Filter is on" else "Filter is off",
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                )
                Text(status(state), style = MaterialTheme.typography.bodyMedium)
            }
            Switch(state.running, onCheckedChange = null)
        }
    }
}

private fun status(s: EngineState): String = when {
    !s.running -> "Turn on to change the whole screen"
    s.needsCapture -> "Waiting for screen capture"
    s.size != null && s.fps > 0f -> "${s.active.label}, ${s.size}, %.0f fps, %.1f ms per frame".format(s.fps, s.frameMs)
    s.size != null -> "${s.active.label}, ${s.size}"
    else -> s.active.label
}

@Composable
private fun ColumnScope.Notices(state: EngineState, openSetup: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    if (state.running && state.needsCapture) {
        Notice("These effects need screen capture.", colors.tertiaryContainer, colors.onTertiaryContainer, "Allow") {
            Startup.askForCapture(context)
        }
    }
    state.error?.let { Notice(it, colors.errorContainer, colors.onErrorContainer, "Open setup", openSetup) }
    state.note?.let { Notice(it, colors.secondaryContainer, colors.onSecondaryContainer, null) {} }
}

@Composable
private fun Notice(
    text: String,
    container: androidx.compose.ui.graphics.Color,
    content: androidx.compose.ui.graphics.Color,
    action: String?,
    onClick: () -> Unit,
) {
    Surface(shape = RoundedCornerShape(20.dp), color = container, contentColor = content, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (action != null) Button(onClick, Modifier.focusRing(RoundedCornerShape(50))) { Text(action) }
        }
    }
}

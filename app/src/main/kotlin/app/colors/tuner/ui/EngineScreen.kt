package app.colors.tuner.ui

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.colors.tuner.data.CaptureMode
import app.colors.tuner.data.Layer
import app.colors.tuner.data.Method
import app.colors.tuner.data.Processor
import app.colors.tuner.data.Quality
import app.colors.tuner.data.Settings
import app.colors.tuner.service.Device
import app.colors.tuner.service.EffectService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun EngineScreen() {
    val context = LocalContext.current
    val settings = remember { Settings.get(context) }
    val config by settings.config.collectAsState()
    val gpu by produceState("") { value = withContext(Dispatchers.Default) { Device.gpuName } }
    val hdrScreen = remember {
        EffectService.hdrOutputAvailable(context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Section("Method") {
            Method.entries.forEach { method ->
                val selected = method == config.method
                val shape = RoundedCornerShape(20.dp)
                Surface(
                    selected = selected, onClick = { settings.update { it.copy(method = method) } },
                    shape = shape, modifier = Modifier.fillMaxWidth().focusRing(shape),
                    color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Row(Modifier.padding(12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        RadioButton(selected, onClick = null)
                        Column {
                            Text(method.label, style = MaterialTheme.typography.titleSmall)
                            Body(method.summary)
                        }
                    }
                }
            }
        }
        Section("Run the live filter on") {
            Choices(Processor.entries, config.processor, { it.label }) { p -> settings.update { it.copy(processor = p) } }
            Body("CPU leaves the graphics chip to your video or game. Try GPU if the processor is the weaker part." + if (gpu.isNotEmpty()) " Your GPU: $gpu." else "")
        }
        Section("Picture") {
            Choices(Layer.entries, config.layer, { it.label }) { l -> settings.update { it.copy(layer = l) } }
            Body(config.layer.summary)
        }
        Section("Filter resolution") {
            Choices(Quality.entries, config.quality, { it.label }) { q -> settings.update { it.copy(quality = q) } }
            Body("Lower is faster. With \"Keep original detail\" the picture itself stays sharp at any setting. Auto starts at a size that suits this device and steps down if frames take too long.")
        }
        Section("Frame rate limit") {
            Choices(listOf(0, 60, 30, 24), config.fpsCap, { if (it == 0) "Auto" else "$it" }) { f -> settings.update { it.copy(fpsCap = f) } }
            Body("Auto follows the screen, or 30 on devices with little memory.")
        }
        if (Build.VERSION.SDK_INT >= 34) {
            Section("Capture") {
                Choices(CaptureMode.entries, config.capture, { it.label }) { m -> settings.update { it.copy(capture = m) } }
                Body("Only change this if the picture is missing or repeats itself. Applies the next time you turn the filter on.")
            }
        }
        if (hdrScreen) {
            Section {
                SwitchRow(
                    "True HDR highlights", "Experimental. Makes bright areas brighter than normal white on this HDR screen. Uses more power.",
                    config.hdrOutput,
                ) { on -> settings.update { it.copy(hdrOutput = on) } }
            }
        }
        Section {
            SwitchRow(
                "Start after reboot", "Comes back on by itself if it was on before.", config.startOnBoot,
            ) { on -> settings.update { it.copy(startOnBoot = on) } }
        }
    }
}

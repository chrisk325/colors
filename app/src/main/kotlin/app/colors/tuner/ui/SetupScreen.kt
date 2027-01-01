package app.colors.tuner.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as SystemSettings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.colors.tuner.R
import app.colors.tuner.data.Settings
import app.colors.tuner.data.UiMode
import app.colors.tuner.engine.Su
import app.colors.tuner.service.Device
import app.colors.tuner.service.FilterAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SetupScreen() {
    val context = LocalContext.current
    val settings = remember { Settings.get(context) }
    val config by settings.config.collectAsState()
    val service by FilterAccessibilityService.instance.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    val scope = rememberCoroutineScope()

    val overlay = remember(refresh) { SystemSettings.canDrawOverlays(context) }
    val usage = remember(refresh) { Device.usageAccess(context) }
    val silent = remember(refresh) { Device.captureWithoutAsking(context) }
    val notifications = remember(refresh) {
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
    val tv = LocalTv.current

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Section("Permissions") {
            Step(
                "Accessibility service", service != null,
                if (tv) "Shows the filter over everything and applies per-app settings."
                else "Recommended. Full-strength filter with working touch, and per-app settings. It cannot read your screen." +
                    if (Build.VERSION.SDK_INT >= 33) " If the switch is greyed out: App info, three dots, Allow restricted settings." else "",
                "Turn on",
            ) { open(context, Intent(SystemSettings.ACTION_ACCESSIBILITY_SETTINGS)) }
            Step("Display over other apps", overlay, "Enough when you only use a remote. With touch or a mouse it limits the filter to 80% strength.", "Allow") {
                open(context, Intent(SystemSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
            }
            Step("Usage access", usage, "Only for per-app settings without the accessibility service.", "Allow") {
                open(context, Intent(SystemSettings.ACTION_USAGE_ACCESS_SETTINGS))
            }
            if (Build.VERSION.SDK_INT >= 33) {
                Step("Notification", notifications, "A quick way to turn the filter off.", "Allow") {
                    askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            Step(
                "Capture without asking", silent,
                "Skips the capture dialog" + (if (Build.VERSION.SDK_INT >= 35) " and keeps the filter alive when you lock the phone" else "") + ". Needs the commands below.",
                null,
            ) {}
        }
        Section("Interface") {
            Choices(UiMode.entries, config.uiMode, { if (it == UiMode.Auto) "Auto" else "${it.label} mode" }) { m ->
                settings.update { it.copy(uiMode = m) }
            }
            Body("Auto detects TVs, boxes and projectors. Switch by hand if it guesses wrong.")
        }
        if (Su.present) {
            Section("Root") {
                Body("This device has root. Grant everything above in one go.")
                Button(
                    onClick = {
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { Device.grantAllAsRoot(context) }
                            Toast.makeText(context, if (ok) "Done" else "Root was refused", Toast.LENGTH_SHORT).show()
                            refresh++
                        }
                    },
                    modifier = Modifier.focusRing(RoundedCornerShape(50)),
                ) { Text("Grant all") }
            }
        }
        Section("Grant everything from a computer") {
            Body("Useful on TVs and projectors that hide these settings. Turn on USB or network debugging, then run:")
            val commands = remember { Device.grantCommands(context).joinToString("\n") }
            SelectionContainer {
                Text("adb shell\n$commands", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
            if (!tv) {
                FilledTonalButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("adb", commands))
                }) { Text("Copy") }
            }
        }
        Section("Good to know") {
            Body("The live filter captures the screen, changes it and draws it back, which adds a slight delay. Turn it off per app for fast games.")
            Body("Protected video (Netflix, Prime Video and similar) cannot be captured. It is shown unchanged instead of black. Only the root method can change it.")
            Body("Nothing is recorded or sent anywhere. The app has no internet permission.")
        }
    }
}

@Composable
private fun Step(title: String, done: Boolean, summary: String, action: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Icon(
            painterResource(R.drawable.ic_setup), if (done) "Granted" else "Not granted", Modifier.size(24.dp),
            tint = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        )
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Body(summary)
        }
        if (action != null && !done) {
            FilledTonalButton(onClick, Modifier.focusRing(RoundedCornerShape(50))) { Text(action) }
        }
    }
}

private fun open(context: Context, intent: Intent) {
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "This device hides that setting. Use the commands at the bottom of this page.", Toast.LENGTH_LONG).show()
    }
}

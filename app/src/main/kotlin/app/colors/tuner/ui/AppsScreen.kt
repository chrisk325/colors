package app.colors.tuner.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import app.colors.tuner.R
import app.colors.tuner.data.AppRule
import app.colors.tuner.data.Settings
import app.colors.tuner.service.Device
import app.colors.tuner.service.FilterAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class AppEntry(val pkg: String, val label: String)

private const val ICON_PX = 96

/** At most ~1.5 MB of icons, loaded as rows scroll in. */
private val icons = LruCache<String, Bitmap>(40)

private fun loadApps(context: Context): List<AppEntry> {
    val pm = context.packageManager
    return listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_HOME)
        .flatMap { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(it), 0) }
        .map { it.activityInfo.applicationInfo }
        .distinctBy { it.packageName }
        .filter { it.packageName != context.packageName }
        .map { AppEntry(it.packageName, it.loadLabel(pm).toString()) }
        .sortedBy { it.label.lowercase() }
}

@Composable
fun AppsScreen() {
    val context = LocalContext.current
    val settings = remember { Settings.get(context) }
    val config by settings.config.collectAsState()
    val apps by produceState<List<AppEntry>?>(null) { value = withContext(Dispatchers.IO) { loadApps(context) } }
    var query by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val service by FilterAccessibilityService.instance.collectAsState()

    val list = apps
    if (list == null) {
        Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) { LoadingIndicator() }
        return
    }
    val open = list.firstOrNull { it.pkg == editing }
    if (open != null) {
        BackHandler { editing = null }
        AppEditor(open, config.rules[open.pkg], { rule ->
            settings.update { c -> c.copy(rules = if (rule == null) c.rules - open.pkg else c.rules + (open.pkg to rule)) }
        }, config.effects) { editing = null }
        return
    }

    // Apps with their own settings come first.
    val visible = remember(list, query, config.rules.keys) {
        list.filter { query.isBlank() || it.label.contains(query.trim(), true) || it.pkg.contains(query.trim(), true) }
            .sortedByDescending { it.pkg in config.rules }
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp, start = 4.dp, end = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                if (service == null && !Device.usageAccess(context)) {
                    Section {
                        Body("To notice which app is open, turn on the accessibility service or usage access in Setup.", MaterialTheme.colorScheme.error)
                    }
                }
                OutlinedTextField(
                    query, { query = it }, Modifier.fillMaxWidth().focusRing(RoundedCornerShape(28.dp)),
                    label = { Text("Search ${list.size} apps") }, singleLine = true, shape = RoundedCornerShape(28.dp),
                )
            }
        }
        items(visible, key = { it.pkg }) { app -> AppRow(app, config.rules[app.pkg]) { editing = app.pkg } }
    }
}

@Composable
private fun AppIcon(pkg: String, modifier: Modifier) {
    val context = LocalContext.current
    val icon by produceState(icons.get(pkg), pkg) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                try {
                    context.packageManager.getApplicationIcon(pkg).toBitmap(ICON_PX, ICON_PX).also { icons.put(pkg, it) }
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                }
            }
        }
    }
    icon?.let { Image(it.asImageBitmap(), null, modifier) } ?: Spacer(modifier)
}

@Composable
private fun AppRow(app: AppEntry, rule: AppRule?, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Surface(
        onClick = onClick, shape = shape, modifier = Modifier.fillMaxWidth().focusRing(shape),
        color = if (rule == null) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(Modifier.padding(12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            AppIcon(app.pkg, Modifier.size(40.dp))
            Text(app.label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(rule.label(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun AppRule?.label() = when (this) {
    null -> "Same as screen"
    AppRule.Bypass -> "Filter off"
    is AppRule.Custom -> "Custom"
}

@Composable
private fun AppEditor(
    app: AppEntry,
    rule: AppRule?,
    onRule: (AppRule?) -> Unit,
    global: app.colors.tuner.data.Effects,
    onBack: () -> Unit,
) {
    val first = remember { FocusRequester() }
    val tv = LocalTv.current
    LaunchedEffect(Unit) { if (tv) runCatching { first.requestFocus() } }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalIconButton(onBack, Modifier.focusRequester(first).focusRing(RoundedCornerShape(50))) {
                Icon(painterResource(R.drawable.ic_back), "Back")
            }
            AppIcon(app.pkg, Modifier.size(36.dp))
            Text(app.label, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val kind = when (rule) {
            null -> 0
            is AppRule.Custom -> 1
            AppRule.Bypass -> 2
        }
        Choices(listOf(0, 1, 2), kind, { listOf("Same as screen", "Custom", "Filter off")[it] }) {
            when (it) {
                0 -> onRule(null)
                1 -> if (rule !is AppRule.Custom) onRule(AppRule.Custom(global))
                else -> onRule(AppRule.Bypass)
            }
        }
        if (rule is AppRule.Custom) {
            EffectPreview(rule.effects, Modifier.widthIn(max = 420.dp).fillMaxWidth().aspectRatio(16f / 9f).clip(CardShape))
            Section { EffectSliders(rule.effects) { onRule(AppRule.Custom(it)) } }
            Body("Takes effect when you open ${app.label}.")
        } else if (rule == AppRule.Bypass) {
            Body("Good for apps with HDR or protected video, and for games that need the lowest delay.")
        }
    }
}

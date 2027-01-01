package app.colors.tuner.ui

import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.colors.tuner.R
import app.colors.tuner.data.Settings
import app.colors.tuner.data.UiMode
import app.colors.tuner.service.Device

enum class Tab(val label: String, @DrawableRes val icon: Int) {
    Tune("Tune", R.drawable.ic_tune),
    Apps("Apps", R.drawable.ic_apps),
    Engine("Engine", R.drawable.ic_engine),
    Setup("Setup", R.drawable.ic_setup),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val settings = Settings.get(this)
        val detectedTv = Device.isTv(this)
        setContent {
            val config by settings.config.collectAsState()
            val tv = when (config.uiMode) {
                UiMode.Auto -> detectedTv
                UiMode.Tv -> true
                UiMode.Mobile -> false
            }
            LaunchedEffect(tv) {
                // The TV layout is landscape only. On a real TV this changes nothing.
                requestedOrientation = when {
                    detectedTv -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    tv -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            }
            ColorsTheme(tv) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    if (tv) TvShell() else MobileShell()
                }
            }
        }
    }
}

@Composable
private fun TabContent(tab: Tab, goTo: (Tab) -> Unit) = when (tab) {
    Tab.Tune -> TuneScreen(openSetup = { goTo(Tab.Setup) })
    Tab.Apps -> AppsScreen()
    Tab.Engine -> EngineScreen()
    Tab.Setup -> SetupScreen()
}

@Composable
private fun MobileShell() {
    var tab by rememberSaveable { mutableStateOf(Tab.Tune) }
    BackHandler(tab != Tab.Tune) { tab = Tab.Tune }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            TopAppBar(title = { Text(if (tab == Tab.Tune) "Colors" else tab.label) }, scrollBehavior = scroll)
        },
        bottomBar = {
            ShortNavigationBar {
                Tab.entries.forEach {
                    ShortNavigationBarItem(
                        selected = it == tab,
                        onClick = { tab = it },
                        icon = { Icon(painterResource(it.icon), null) },
                        label = { Text(it.label) },
                    )
                }
            }
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 640.dp).padding(horizontal = 16.dp)) { TabContent(tab) { tab = it } }
        }
    }
}

@Composable
private fun TvShell() {
    var tab by rememberSaveable { mutableStateOf(Tab.Tune) }
    BackHandler(tab != Tab.Tune) { tab = Tab.Tune }
    Row(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 20.dp)) {
        NavigationRail(Modifier.fillMaxHeight(), containerColor = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxHeight(), verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
                Tab.entries.forEach {
                    NavigationRailItem(
                        selected = it == tab,
                        onClick = { tab = it },
                        icon = { Icon(painterResource(it.icon), null) },
                        label = { Text(it.label) },
                        modifier = Modifier.padding(vertical = 6.dp).focusRing(RoundedCornerShape(20.dp)),
                    )
                }
            }
        }
        Box(Modifier.fillMaxSize().padding(start = 20.dp)) { TabContent(tab) { tab = it } }
    }
}

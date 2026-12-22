package sk.firn.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import sk.firn.app.ui.FirnTheme
import sk.firn.app.ui.HistoryScreen
import sk.firn.app.ui.LocalStatus
import sk.firn.app.ui.Muted
import sk.firn.app.ui.Page
import sk.firn.app.ui.Panel
import sk.firn.app.ui.RecordScreen
import sk.firn.app.ui.ResortScreen
import sk.firn.app.ui.ResortsScreen
import sk.firn.app.ui.RideScreen
import sk.firn.app.ui.Title

private enum class Tab(val label: String, val icon: Int) {
    RESORTS("Strediská", R.drawable.ic_resorts),
    RECORD("Záznam", R.drawable.ic_record),
    HISTORY("História", R.drawable.ic_history),
    SETTINGS("Nastavenia", R.drawable.ic_settings),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Umelá jazda: adb shell am start -n sk.firn.app/.MainActivity --ez simulate true (iba debug)
        val simulate = BuildConfig.DEBUG && intent.getBooleanExtra("simulate", false)
        setContent { FirnTheme { Root(simulate) } }
    }
}

@Composable
private fun Root(simulate: Boolean) {
    var tab by rememberSaveable { mutableStateOf(if (simulate) Tab.RECORD else Tab.RESORTS) }
    var resort by rememberSaveable { mutableStateOf<String?>(null) }
    var ride by rememberSaveable { mutableStateOf<Long?>(null) }
    BackHandler(tab != Tab.RESORTS || resort != null) {
        when {
            tab == Tab.RESORTS -> resort = null
            tab == Tab.HISTORY && ride != null -> ride = null
            else -> tab = Tab.RESORTS
        }
    }
    Scaffold(bottomBar = {
        NavigationBar {
            for (t in Tab.entries) NavigationBarItem(
                selected = tab == t,
                onClick = {
                    if (tab == t) { resort = null; ride = null }
                    tab = t
                },
                icon = { Icon(painterResource(t.icon), null) },
                label = { Text(t.label) },
            )
        }
    }) { padding ->
        Box(Modifier.padding(padding)) {
            when (tab) {
                Tab.RESORTS -> resort?.let { ResortScreen(it) } ?: ResortsScreen { resort = it }
                Tab.RECORD -> RecordScreen(simulate)
                Tab.HISTORY -> ride?.let { RideScreen(it) { ride = null } } ?: HistoryScreen { ride = it }
                Tab.SETTINGS -> SettingsScreen()
            }
        }
    }
}

@Composable
private fun SettingsScreen() {
    val settings = LocalContext.current.firn.settings
    var text by rememberSaveable { mutableStateOf(settings.server) }
    var saved by remember { mutableStateOf<Boolean?>(null) }
    Page {
        item { Title("Nastavenia") }
        item {
            Panel {
                OutlinedTextField(
                    text, { text = it; saved = null }, Modifier.fillMaxWidth(), label = { Text("Adresa servera") },
                    singleLine = true, isError = saved == false,
                )
                Muted(if (BuildConfig.DEBUG) "Napríklad http://127.0.0.1:8000 pri adb reverse" else "Adresa musí začínať https://")
                Button({ saved = settings.setServer(text) }) { Text("Uložiť") }
                when (saved) {
                    true -> Muted("Adresa je uložená", LocalStatus.current.open)
                    false -> Muted("Adresa nie je platná. Zadaj ju bez cesty, napríklad https://firn.example", LocalStatus.current.closed)
                    null -> Unit
                }
            }
        }
        item { Muted("Firn ${BuildConfig.VERSION_NAME}. Osobný projekt, nie je spojený so strediskami.") }
    }
}

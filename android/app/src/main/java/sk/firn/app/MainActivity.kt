package sk.firn.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import sk.firn.app.ui.FirnTheme
import sk.firn.app.ui.HistoryScreen
import sk.firn.app.ui.Muted
import sk.firn.app.ui.Page
import sk.firn.app.ui.Panel
import sk.firn.app.ui.RecordScreen
import sk.firn.app.ui.ResortScreen
import sk.firn.app.ui.ResortsScreen
import sk.firn.app.ui.RideScreen
import sk.firn.app.ui.Subtitle
import sk.firn.app.ui.Title

private enum class Tab(val label: String, val icon: Int) {
    RESORTS("Strediská", R.drawable.ic_resorts),
    RECORD("Záznam", R.drawable.ic_record),
    HISTORY("História", R.drawable.ic_history),
    ABOUT("O aplikácii", R.drawable.ic_about),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Umelá jazda: adb shell am start -n sk.firn.app/.MainActivity --ez simulate true (iba debug)
        val simulate = BuildConfig.DEBUG && intent.getBooleanExtra("simulate", false)
        if (savedInstanceState == null) receive(intent)
        setContent { FirnTheme { Root(simulate) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    /** Súbor zdieľaný z inej aplikácie, napríklad GPX z Bergfexu. */
    private fun receive(intent: Intent) {
        val uris = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }
        if (uris.isNotEmpty()) firn.importer.files(uris)
    }
}

@Composable
private fun Root(simulate: Boolean) {
    var tab by rememberSaveable { mutableStateOf(if (simulate) Tab.RECORD else Tab.RESORTS) }
    var resort by rememberSaveable { mutableStateOf<String?>(null) }
    var ride by rememberSaveable { mutableStateOf<Long?>(null) }
    val importing by LocalContext.current.firn.importer.state.collectAsStateWithLifecycle()
    LaunchedEffect(importing != null) { if (importing != null) { tab = Tab.HISTORY; ride = null } }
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
                Tab.ABOUT -> AboutScreen()
            }
        }
    }
}

@Composable
private fun AboutScreen() = Page {
    item { Title("O aplikácii") }
    item {
        Panel {
            Subtitle("Odkiaľ sú údaje")
            Text("Telefón číta weby stredísk priamo, bez servera: jasna.sk, kubinska.sk, snowparadise.sk a skiparkkalnica.sk. Každé stredisko najviac raz za 30 minút, v noci raz za 2 hodiny.")
            Muted("Predpoveď: Weather data by Open-Meteo.com (CC BY 4.0)")
            Muted("Mapy: © OpenStreetMap (ODbL), OpenMapTiles, OpenFreeMap")
        }
    }
    item {
        Panel {
            Subtitle("Súkromie")
            Text("Jazdy sú uložené iba v tomto zariadení. Aplikácia nemá účet ani vlastný server.")
            Muted("Podklad mapy sa sťahuje z OpenFreeMap, ten preto vidí, ktorú oblasť si prezeráš. Samotná trasa sa neposiela.")
        }
    }
    item { Muted("Firn ${BuildConfig.VERSION_NAME}. Osobný projekt, nie je spojený so strediskami. Pred cestou si stav over na webe strediska.") }
}

package sk.firn.app

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import sk.firn.app.data.FirnDb
import sk.firn.app.data.ResortRepository
import sk.firn.app.data.normalizeServer

class FirnApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val dao by lazy { FirnDb.open(this).dao() }
    val settings by lazy { Settings(this) }
    val repository by lazy { ResortRepository(dao) { settings.server } }

    override fun onCreate() {
        super.onCreate()
        // Nový proces = žiadny záznam nebeží. Čo ostalo otvorené, prerušil pád alebo systém.
        recovery = scope.launch { dao.closeInterrupted() }
    }

    lateinit var recovery: kotlinx.coroutines.Job
        private set
}

val Context.firn: FirnApp get() = applicationContext as FirnApp

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val server: String get() = prefs.getString("server", null) ?: DEFAULT_SERVER

    fun setServer(input: String): Boolean {
        val url = normalizeServer(input, allowHttp = BuildConfig.DEBUG) ?: return false
        prefs.edit().putString("server", url).apply()
        return true
    }

    private companion object { const val DEFAULT_SERVER = "http://127.0.0.1:8000" }
}

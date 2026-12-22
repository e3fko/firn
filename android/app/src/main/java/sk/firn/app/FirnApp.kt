package sk.firn.app

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import sk.firn.app.data.Fetcher
import sk.firn.app.data.FirnDb
import sk.firn.app.data.Importer
import sk.firn.app.data.ResortRepository
import sk.firn.app.data.RoomStorage
import sk.firn.app.track.Pistes

class FirnApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val dao by lazy { FirnDb.open(this).dao() }
    val repository by lazy { ResortRepository(RoomStorage(dao), Fetcher(), scope, ::isOnline) }

    val pistes by lazy { Pistes(assets.list("").orEmpty().filter { it.endsWith(".geojson") }.map { name -> assets.open(name).bufferedReader().use { it.readText() } }) }
    val importer by lazy { Importer(this, dao, scope) { pistes } }

    override fun onCreate() {
        super.onCreate()
        // Nový proces = žiadny záznam nebeží. Čo ostalo otvorené, prerušil pád alebo systém.
        recovery = scope.launch {
            dao.closeInterrupted()
            dao.dropServerResponses()
        }
    }

    lateinit var recovery: Job
        private set

    private fun isOnline(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java)
        val network = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return network.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}

val Context.firn: FirnApp get() = applicationContext as FirnApp

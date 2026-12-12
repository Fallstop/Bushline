package nz.bushline.app.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress
import java.net.URL
import java.net.URLConnection

/** Only explicit offline areas and whole-country routing use these connections. Interactive
 * map tiles and small route queries continue to use the system default. */
class DownloadNetworks(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val prefs = context.getSharedPreferences("map", Context.MODE_PRIVATE)
    private val preference by lazy { MutableStateFlow(prefs.getBoolean(KEY, false)) }
    val unmeteredOnly by lazy { preference.asStateFlow() }

    fun setUnmeteredOnly(on: Boolean) {
        prefs.edit { putBoolean(KEY, on) }
        preference.value = on
    }

    /** Check the active route, including VPN policy. Never search for a second network to bypass it. */
    private fun unmetered(): Network? {
        val network = manager.activeNetwork ?: return null
        return network.takeIf {
            manager.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        }
    }

    val waiting get() = unmeteredOnly.value && unmetered() == null

    // Bind the actual transfer, not just its start condition. A request queued while Wi-Fi
    // disconnects cannot fall through to a pooled connection on mobile data.
    private fun required(): Network = unmetered() ?: throw WaitingForUnmetered()

    fun open(url: URL): URLConnection =
        if (unmeteredOnly.value) required().openConnection(url) else url.openConnection()

    private var bound: Pair<Network, OkHttpClient>? = null

    @Synchronized fun client(base: OkHttpClient): OkHttpClient {
        if (!unmeteredOnly.value) return base
        val network = required()
        bound?.let { if (it.first == network) return it.second }
        val client = base.newBuilder().socketFactory(network.socketFactory)
            .connectionPool(ConnectionPool()).dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = network.getAllByName(hostname).toList()
            }).build()
        bound = network to client
        return client
    }

    companion object { private const val KEY = "offline_unmetered_only" }
}

class WaitingForUnmetered : IOException("Waiting for an unmetered network")

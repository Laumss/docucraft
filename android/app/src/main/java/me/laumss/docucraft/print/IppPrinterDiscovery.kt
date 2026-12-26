package me.laumss.docucraft.print

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.PluginIdentity
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.settings.AppSettings

object IppPrinterDiscovery {

    private const val TAG = "IppPrinterDiscovery"
    private const val SERVICE_TYPE = "_ipp._tcp"

    data class DiscoveredPrinter(
        val name: String,
        val host: String,
        val port: Int,
        val model: String,
        val path: String = "/ipp/print",
        val formats: String = "",
        /** Use Color=T/F from the mDNS TXT record, falling back to URF capabilities. */
        val color: Boolean? = null,
        /** URF capability string from the mDNS TXT record. */
        val urf: String = "",
        /** Track advertised TLS support for connection fallback. */
        val tlsSupported: Boolean = false,
    ) {
        val key: String get() = "$host:$port"
    }

    data class DiscoveryHints(
        val formats: List<String>,
        val urfTokens: List<String>,
        val color: Boolean?,
        val path: String?,
        val tlsSupported: Boolean,
    )

    private val printers = ConcurrentHashMap<String, DiscoveredPrinter>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val subnetProbeRunning = AtomicBoolean(false)
    @Volatile private var nsdManager: NsdManager? = null
    @Volatile private var listener: NsdManager.DiscoveryListener? = null
    @Volatile private var multicastLock: WifiManager.MulticastLock? = null
    @Volatile private var lifecycleToken = 0
    private var resolveQueue = ArrayDeque<NsdServiceInfo>()
    @Volatile private var resolving = false

    fun start(ctx: Context) {
        if (listener != null) return
        lifecycleToken++
        val mgr = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        nsdManager = mgr
        try {
            val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("hardcopy-ipp-discovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "multicast lock unavailable", e)
        }

        val dl = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                AppLog.d(TAG, "discovery started: $serviceType")
            }
            override fun onDiscoveryStopped(serviceType: String) {
                AppLog.d(TAG, "discovery stopped: $serviceType")
            }
            override fun onServiceFound(info: NsdServiceInfo) {
                if (listener !== this) return
                AppLog.d(TAG, "found: ${info.serviceName}")
                enqueueResolve(info)
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                // Keep the last resolved result so a transient mDNS loss does not empty the UI.
                AppLog.d(TAG, "lost (retained): ${info.serviceName}")
            }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                AppLog.w(TAG, "start failed: $errorCode")
                if (listener !== this) return
                listener = null
                try { multicastLock?.release() } catch (error: Exception) { AppLog.d("IppPrinterDiscovery", "Optional operation failed", error) }
                multicastLock = null
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                AppLog.w(TAG, "stop failed: $errorCode")
            }
        }
        listener = dl
        try {
            mgr.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, dl)
        } catch (e: Exception) {
            AppLog.e(TAG, "discoverServices failed", e)
            if (listener === dl) listener = null
            try { multicastLock?.release() } catch (error: Exception) { AppLog.d("IppPrinterDiscovery", "Optional operation failed", error) }
            multicastLock = null
        }
    }

    fun restart(ctx: Context) {
        stop()
        val appCtx = ctx.applicationContext
        val token = lifecycleToken
        mainHandler.postDelayed({
            if (lifecycleToken == token && listener == null) start(appCtx)
        }, 400)
    }

    fun stop() {
        lifecycleToken++
        val dl = listener
        listener = null
        if (dl != null) {
            try { nsdManager?.stopServiceDiscovery(dl) } catch (error: Exception) { AppLog.d("IppPrinterDiscovery", "Optional operation failed", error) }
        }
        nsdManager = null
        try { multicastLock?.release() } catch (error: Exception) { AppLog.d("IppPrinterDiscovery", "Optional operation failed", error) }
        multicastLock = null
        synchronized(resolveQueue) {
            resolveQueue.clear()
            resolving = false
        }
    }

    fun getPrinters(): List<DiscoveredPrinter> =
        printers.values.sortedWith(compareBy({ it.name.lowercase() }, { it.host }))

    /** Use discovery hints if the preflight IPP query fails. */
    fun colorHint(host: String, port: Int): Boolean? = printers["$host:$port"]?.color

    /** Collect format, URF, color and path hints from this discovery pass. */
    fun hintsFor(host: String, port: Int): DiscoveryHints? {
        val p = printers["$host:$port"] ?: return null
        val formats = p.formats.split(',')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
        val urfTokens = p.urf.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return DiscoveryHints(
            formats = formats,
            urfTokens = urfTokens,
            color = p.color,
            path = p.path.takeIf { it.isNotBlank() },
            tlsSupported = p.tlsSupported,
        )
    }

    fun probeLocalSubnet(ctx: Context) {
        if (!subnetProbeRunning.compareAndSet(false, true)) return
        val appCtx = ctx.applicationContext
        Thread {
            // Restore DocuCraft's identity before creating the worker pool.
            PluginIdentity.claim()
            val localAddress = findLocalIpv4(appCtx)
            if (localAddress == null) {
                AppLog.w(TAG, "subnet probe skipped: no local IPv4 address")
                subnetProbeRunning.set(false)
                return@Thread
            }

            val octets = localAddress.hostAddress?.split('.')
            if (octets == null || octets.size != 4) {
                subnetProbeRunning.set(false)
                return@Thread
            }
            val prefix = "${octets[0]}.${octets[1]}.${octets[2]}"
            val localHost = localAddress.hostAddress
            AppLog.i(TAG, "subnet IPP probe started: $prefix.0/24")

            val executor = Executors.newFixedThreadPool(24)
            for (last in 1..254) {
                val host = "$prefix.$last"
                if (host == localHost || printers.containsKey("$host:631")) continue
                executor.execute {
                    PluginIdentity.claim()
                    try {
                        Socket().use { socket ->
                            socket.connect(InetSocketAddress(host, 631), 250)
                        }
                        val printer = DiscoveredPrinter(
                            name = Strings.t("ipp_printer_named", host),
                            host = host,
                            port = 631,
                            model = Strings.t("probe_model"),
                        )
                        printers.putIfAbsent(printer.key, printer)
                        AppLog.i(TAG, "subnet probe found: $printer")
                    } catch (_: java.io.IOException) {
                        return@execute // No printer answered at this address.
                    } catch (error: SecurityException) {
                        AppLog.w(TAG, "Printer permission expired", error)
                    }
                }
            }
            executor.shutdown()
            try { executor.awaitTermination(12, TimeUnit.SECONDS) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            executor.shutdownNow()
            subnetProbeRunning.set(false)
            AppLog.i(TAG, "subnet IPP probe finished")
        }.start()
    }

    @Suppress("DEPRECATION") // API 27 firmware exposes interfaces via ConnectivityManager.allNetworks.
    private fun findLocalIpv4(ctx: Context): Inet4Address? {
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return null
            for (network in cm.allNetworks) {
                val props = cm.getLinkProperties(network) ?: continue
                val address = props.linkAddresses
                    .map { it.address }
                    .filterIsInstance<Inet4Address>()
                    .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
                if (address != null) return address
            }
            null
        } catch (e: Exception) {
            AppLog.w(TAG, "local IPv4 lookup failed", e)
            null
        }
    }

    private fun enqueueResolve(info: NsdServiceInfo) {
        synchronized(resolveQueue) {
            resolveQueue.addLast(info)
            if (!resolving) resolveNext()
        }
    }

    @Suppress("DEPRECATION") // Supernote API 27 needs the serial ResolveListener API.
    private fun resolveNext() {
        val token = lifecycleToken
        val mgr = nsdManager ?: run {
            synchronized(resolveQueue) { resolving = false }
            return
        }
        val info: NsdServiceInfo
        synchronized(resolveQueue) {
            info = resolveQueue.removeFirstOrNull() ?: run { resolving = false; return }
            resolving = true
        }
        try {
            mgr.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {
                    if (token != lifecycleToken) return
                    AppLog.w(TAG, "resolve failed: ${si.serviceName} error=$errorCode")
                    resolveNext()
                }
                override fun onServiceResolved(si: NsdServiceInfo) {
                    if (token != lifecycleToken) return
                    try {
                        val host = si.host?.hostAddress
                        if (host == null) {
                            AppLog.w(TAG, "resolved without host: ${si.serviceName}")
                            return
                        }
                        val path = normalizePath(txtAttr(si, "rp"))
                        val printer = DiscoveredPrinter(
                            name = si.serviceName,
                            host = host,
                            port = si.port,
                            model = txtAttr(si, "ty"),
                            path = path,
                            formats = txtAttr(si, "pdl"),
                            color = txtColor(si),
                            urf = txtAttr(si, "URF"),
                            tlsSupported = txtAttr(si, "TLS").isNotBlank(),
                        )
                        printers[printer.key] = printer
                        AppLog.i(TAG, "resolved: $printer")
                    } finally {
                        resolveNext()
                    }
                }
            })
        } catch (e: Exception) {
            AppLog.e(TAG, "resolveService failed", e)
            resolveNext()
        }
    }

    private fun normalizePath(value: String): String {
        val path = value.trim()
        return when {
            path.isEmpty() -> "/ipp/print"
            path.startsWith("/") -> path
            else -> "/$path"
        }
    }

    private fun txtColor(info: NsdServiceInfo): Boolean? {
        when (txtAttr(info, "Color").trim().uppercase()) {
            "T" -> return true
            "F" -> return false
        }
        val urf = txtAttr(info, "URF")
        if (urf.isBlank()) return null
        return urf.split(',').any { it.trim().equals("SRGB24", ignoreCase = true) }
    }

    private fun txtAttr(info: NsdServiceInfo, key: String): String {
        return try {
            val map = info.attributes
            val value = map.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
            value?.let { String(it, Charsets.UTF_8) } ?: ""
        } catch (error: Exception) {
            AppLog.d(TAG, "No DNS TXT value for $key", error)
            ""
        }
    }

    // --- Default printer persistence ---
    private const val PREFS_NAME = AppSettings.NAME
    private const val KEY_DEFAULT_HOST = "default_printer_host"
    private const val KEY_DEFAULT_PORT = "default_printer_port"
    private const val KEY_DEFAULT_NAME = "default_printer_name"
    private const val KEY_DEFAULT_PATH = "default_printer_path"
    private const val KEY_DEFAULT_FORMATS = "default_printer_formats"
    private const val KEY_DEFAULT_URF = "default_printer_urf"
    private const val KEY_DEFAULT_TLS = "default_printer_tls"
    private const val KEY_DEFAULT_COLOR = "default_printer_color"

    fun getDefaultPrinter(ctx: Context): DiscoveredPrinter? {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, 0)
        val host = prefs.getString(KEY_DEFAULT_HOST, null) ?: return null
        val colorStr = prefs.getString(KEY_DEFAULT_COLOR, null)
        val savedColor = when (colorStr) {
            "true" -> true
            "false" -> false
            else -> null
        }
        return DiscoveredPrinter(
            name = prefs.getString(KEY_DEFAULT_NAME, "")?.ifEmpty { host } ?: host,
            host = host,
            port = prefs.getInt(KEY_DEFAULT_PORT, 631),
            model = Strings.t("saved_model"),
            path = prefs.getString(KEY_DEFAULT_PATH, "/ipp/print") ?: "/ipp/print",
            formats = prefs.getString(KEY_DEFAULT_FORMATS, "") ?: "",
            color = savedColor,
            tlsSupported = prefs.getBoolean(KEY_DEFAULT_TLS, false),
            urf = prefs.getString(KEY_DEFAULT_URF, "") ?: "",
        )
    }

    fun setDefaultPrinter(ctx: Context, printer: DiscoveredPrinter?) {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, 0)
        if (printer == null) {
            prefs.edit()
                .remove(KEY_DEFAULT_HOST)
                .remove(KEY_DEFAULT_PORT)
                .remove(KEY_DEFAULT_NAME)
                .remove(KEY_DEFAULT_PATH)
                .remove(KEY_DEFAULT_FORMATS)
                .remove(KEY_DEFAULT_URF)
                .remove(KEY_DEFAULT_COLOR)
                .remove(KEY_DEFAULT_TLS)
                .apply()
        } else {
            prefs.edit()
                .putString(KEY_DEFAULT_HOST, printer.host)
                .putInt(KEY_DEFAULT_PORT, printer.port)
                .putString(KEY_DEFAULT_NAME, printer.name)
                .putString(KEY_DEFAULT_PATH, printer.path)
                .putString(KEY_DEFAULT_FORMATS, printer.formats)
                .putString(KEY_DEFAULT_URF, printer.urf)
                .putBoolean(KEY_DEFAULT_TLS, printer.tlsSupported)
                .putString(KEY_DEFAULT_COLOR, printer.color?.toString() ?: "")
                .apply()
        }
    }
}

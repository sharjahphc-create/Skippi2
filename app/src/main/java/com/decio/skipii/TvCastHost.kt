package com.decio.skipii

import android.content.Context
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.BufferedInputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * TV-side Phone-to-TV receiver ("Play on TV").
 * Advertises `_skipii._tcp.` on the local network via [NsdManager] and runs a small LAN-only
 * authenticated HTTP listener ONLY while the TV activity is foregrounded ([start] in onStart,
 * [stop] in onStop) so no ports remain open when Skipii is backgrounded.
 */
object TvCastHost {
    private const val TAG = "SkipiiCastHost"
    private const val SOCKET_TIMEOUT_MS = 10_000
    private const val PREF_TV_ID = "tv_id"
    private const val PREF_CLIENTS = "paired_clients"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lifecycleLock = Any()
    private val pairing = CastPairingManager()
    private val signInKeys = TvSignInKeyStore()

    private var appContext: Context? = null
    private var store: SecureStore? = null
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workerPool: ExecutorService? = null
    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    /** Snapshot updated from the TV UI so `/status` never blocks on or mutates Compose state off-thread. */
    @Volatile
    var currentStatus: CastTvStatus = CastTvStatus()

    /** Stable random TV identifier advertised in NSD TXT records so phones recognize a paired TV across IP/port changes. */
    var tvId: String = ""
        private set

    var tvName: String by mutableStateOf("Skipii TV")
        private set

    var isListening: Boolean by mutableStateOf(false)
        private set

    var listeningPort: Int by mutableStateOf(0)
        private set

    var lanHostIp: String? by mutableStateOf(null)
        private set

    /** True while the TV pairing modal should be shown (either opened by the user or triggered by a phone). */
    var pairingDialogOpen: Boolean by mutableStateOf(false)
        private set

    /** True while the full-screen TV "Sign in with your phone" dialog is visible. */
    var signInDialogOpen: Boolean by mutableStateOf(false)
        private set

    /** True after the phone pairs while [signInDialogOpen] is open and is encrypting/pushing the session. */
    var signInAwaitingSession: Boolean by mutableStateOf(false)
        private set

    /** Fingerprint of the one-time key behind the sign-in QR code; null while no sign-in screen is open. */
    var signInKeyFingerprint: String? by mutableStateOf(null)
        private set

    /** Monotonically numbered sign-in completion event consumed by TvCinematicShell to refresh feeds & player. */
    data class SignInSuccessEvent(val seq: Long, val accountName: String)

    var signInSuccessEvent: SignInSuccessEvent? by mutableStateOf(null)
        private set

    var activeChallenge: PairingChallenge? by mutableStateOf(null)
        private set

    var pairedClients: List<PairedClient> by mutableStateOf(emptyList())
        private set

    /** Monotonically numbered command delivered to the TV UI shell on the main thread. */
    data class IncomingCommand(val seq: Long, val command: CastCommand, val senderName: String)

    var pendingCommand: IncomingCommand? by mutableStateOf(null)
        private set

    /** Short TV-side confirmation message when a phone pairs or sends an action. */
    var notice: String? by mutableStateOf(null)

    private var commandSeq = 0L
    private var signInSeq = 0L

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        val secure = SecureStore(app, "tv_cast_host")
        store = secure
        tvId = secure.get(PREF_TV_ID)?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString().also {
            secure.put(PREF_TV_ID, it)
        }
        tvName = resolveFriendlyTvName(app)
        pairing.loadPersisted(secure.get(PREF_CLIENTS))
        pairedClients = pairing.pairedClients()
    }

    /** Starts the LAN listener and NSD advertisement. Safe to call repeatedly from onStart(). */
    fun start(context: Context) {
        val app = context.applicationContext
        if (appContext == null) init(app)
        synchronized(lifecycleLock) {
            if (serverSocket != null && serverSocket?.isClosed == false) return
            tvName = resolveFriendlyTvName(app)
            val socket = try {
                // Ephemeral OS-assigned port; every accepted peer is verified against CastLanGuard before reading.
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(0))
                }
            } catch (e: Exception) {
                AppLog.w(TAG, "couldn't open TV cast socket: ${e.javaClass.simpleName}")
                return
            }
            val port = socket.localPort
            serverSocket = socket
            val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "SkipiiCastWorker").apply { isDaemon = true } }
            workerPool = pool

            val thread = Thread({ acceptLoop(socket, pool) }, "SkipiiCastAccept").apply { isDaemon = true }
            acceptThread = thread
            thread.start()

            acquireMulticastLock(app)
            registerNsd(app, port)
            val lanIp = resolveLanIpv4()
            AppLog.i(TAG, "TV cast listener started on port $port as \"$tvName\"")
            mainHandler.post {
                isListening = true
                listeningPort = port
                lanHostIp = lanIp
            }
        }
    }

    /** Stops NSD advertisement and closes the listening socket so zero ports stay open in the background. */
    fun stop() {
        synchronized(lifecycleLock) {
            unregisterNsd()
            releaseMulticastLock()
            runCatching { serverSocket?.close() }
            serverSocket = null
            acceptThread?.interrupt()
            acceptThread = null
            workerPool?.shutdownNow()
            workerPool = null
            pairing.cancelChallenge()
            signInKeys.destroy()
            AppLog.i(TAG, "TV cast listener stopped")
            mainHandler.post {
                isListening = false
                listeningPort = 0
                lanHostIp = null
                signInKeyFingerprint = null
                activeChallenge = null
                pairingDialogOpen = false
                signInDialogOpen = false
                signInAwaitingSession = false
            }
        }
    }

    /** Opens the TV pairing dialog on demand (e.g., from the TV sidebar) with a fresh or active 4-digit code. */
    fun openPairingDialog(forceNew: Boolean = false) {
        val challenge = pairing.startChallenge(requesterName = null, forceNew = forceNew)
        mainHandler.post {
            activeChallenge = challenge
            signInDialogOpen = false
            signInAwaitingSession = false
            pairingDialogOpen = true
        }
    }

    fun closePairingDialog() {
        pairing.cancelChallenge()
        mainHandler.post {
            activeChallenge = null
            pairingDialogOpen = false
        }
    }

    /** Opens the full-screen TV "Sign in with your phone" dialog with a fresh 4-digit code and backup QR info. */
    fun openPhoneSignInDialog(context: Context? = appContext) {
        if (context != null && !isListening) start(context)
        val keyFingerprint = signInKeys.openWindow()
        val challenge = pairing.startChallenge(requesterName = null, forceNew = true)
        val lanIp = resolveLanIpv4()
        val port = serverSocket?.localPort ?: listeningPort
        mainHandler.post {
            if (lanIp != null) lanHostIp = lanIp
            if (port > 0) listeningPort = port
            activeChallenge = challenge
            pairingDialogOpen = false
            signInAwaitingSession = false
            signInKeyFingerprint = keyFingerprint
            signInDialogOpen = true
        }
    }

    fun closePhoneSignInDialog() {
        pairing.cancelChallenge()
        signInKeys.closeWindow() // from here on /signin/start and /signin/push answer 403
        mainHandler.post {
            signInKeyFingerprint = null
            activeChallenge = null
            signInDialogOpen = false
            signInAwaitingSession = false
        }
    }

    fun consumeSignInSuccess(seq: Long) {
        if (signInSuccessEvent?.seq == seq) signInSuccessEvent = null
    }

    fun refreshPairingCode() {
        val challenge = pairing.startChallenge(requesterName = activeChallenge?.requesterName, forceNew = true)
        val lanIp = resolveLanIpv4()
        val keyFingerprint = if (signInDialogOpen) signInKeys.openWindow() else null
        mainHandler.post {
            if (lanIp != null) lanHostIp = lanIp
            activeChallenge = challenge
            if (keyFingerprint != null) signInKeyFingerprint = keyFingerprint
            signInAwaitingSession = false
        }
    }

    fun unpairAll() {
        pairing.unpairAll()
        persistClients()
        mainHandler.post {
            pairedClients = emptyList()
            activeChallenge = null
            notice = str(R.string.tv_cast_unpaired_toast)
        }
    }

    fun consumeCommand(seq: Long) {
        if (pendingCommand?.seq == seq) pendingCommand = null
    }

    private fun persistClients() {
        store?.put(PREF_CLIENTS, pairing.exportPersisted())
    }

    private fun acceptLoop(socket: ServerSocket, pool: ExecutorService) {
        while (!socket.isClosed && !Thread.currentThread().isInterrupted) {
            val client = try {
                socket.accept()
            } catch (_: SocketException) {
                break
            } catch (e: Exception) {
                if (!socket.isClosed) AppLog.w(TAG, "accept error: ${e.javaClass.simpleName}")
                break
            }
            if (!CastLanGuard.isLanAddress(client.inetAddress)) {
                AppLog.w(TAG, "rejected non-LAN cast connection")
                runCatching { client.close() }
                continue
            }
            try {
                pool.execute { handleClient(client) }
            } catch (_: Exception) {
                runCatching { client.close() }
            }
        }
    }

    private fun handleClient(client: Socket) {
        try {
            client.soTimeout = SOCKET_TIMEOUT_MS
            val req = CastHttpCodec.readRequest(BufferedInputStream(client.getInputStream(), 8192))
            if (req == null) {
                CastHttpCodec.writeJsonResponse(client.getOutputStream(), 400, "Bad Request", JSONObject().put("error", "bad_request"))
                return
            }
            val out = client.getOutputStream()
            when {
                req.method == "GET" && req.path == "/ping" -> {
                    val authed = pairing.verifyBearer(req.bearerToken()) != null
                    CastHttpCodec.writeJsonResponse(
                        out,
                        200,
                        "OK",
                        JSONObject()
                            .put("tvId", tvId)
                            .put("tvName", tvName)
                            .put("version", CastProtocol.PROTOCOL_VERSION)
                            .put("paired", authed),
                    )
                }

                req.method == "POST" && req.path == "/pair/start" -> {
                    val body = parseJsonOrEmpty(req.body)
                    val requester = CastProtocol.sanitizeName(body.optString("deviceName"), "Phone")
                    val lockout = pairing.lockoutRemainingMs()
                    if (lockout > 0L) {
                        CastHttpCodec.writeJsonResponse(
                            out,
                            429,
                            "Too Many Requests",
                            JSONObject().put("error", "locked").put("retryAfterMs", lockout),
                        )
                        return
                    }
                    val forceNew = body.optBoolean("forceNew", false)
                    val challenge = pairing.startChallenge(requesterName = requester, forceNew = forceNew)
                    if (challenge == null) {
                        CastHttpCodec.writeJsonResponse(
                            out,
                            429,
                            "Too Many Requests",
                            JSONObject().put("error", "locked").put("retryAfterMs", pairing.lockoutRemainingMs()),
                        )
                        return
                    }
                    mainHandler.post {
                        activeChallenge = challenge
                        if (!signInDialogOpen) {
                            pairingDialogOpen = true
                        }
                    }
                    CastHttpCodec.writeJsonResponse(
                        out,
                        200,
                        "OK",
                        JSONObject()
                            .put("tvId", tvId)
                            .put("tvName", tvName)
                            .put("expiresInMs", (challenge.expiresAtMs - System.currentTimeMillis()).coerceAtLeast(1_000L)),
                    )
                }

                req.method == "POST" && req.path == "/pair/confirm" -> {
                    val body = parseJsonOrEmpty(req.body)
                    val code = body.optString("code", "")
                    val clientId = body.optString("clientId", "")
                    val deviceName = body.optString("deviceName", "Phone")
                    when (val result = pairing.confirmPairing(code, clientId, deviceName)) {
                        is PairConfirmResult.Paired -> {
                            persistClients()
                            val snapshot = pairing.pairedClients()
                            mainHandler.post {
                                pairedClients = snapshot
                                activeChallenge = null
                                pairingDialogOpen = false
                                if (signInDialogOpen) {
                                    // Keep the phone sign-in dialog open while the phone completes /signin/start + /signin/push.
                                    signInAwaitingSession = true
                                } else {
                                    notice = str(R.string.tv_cast_paired_toast, result.client.name)
                                }
                            }
                            CastHttpCodec.writeJsonResponse(
                                out,
                                200,
                                "OK",
                                JSONObject()
                                    .put("token", result.token)
                                    .put("tvId", tvId)
                                    .put("tvName", tvName),
                            )
                        }
                        PairConfirmResult.InvalidCode -> {
                            CastHttpCodec.writeJsonResponse(
                                out,
                                403,
                                "Forbidden",
                                JSONObject().put("error", "invalid_code"),
                            )
                        }
                        PairConfirmResult.Expired -> {
                            mainHandler.post { activeChallenge = null }
                            CastHttpCodec.writeJsonResponse(
                                out,
                                410,
                                "Gone",
                                JSONObject().put("error", "expired"),
                            )
                        }
                        is PairConfirmResult.LockedOut -> {
                            mainHandler.post { activeChallenge = null }
                            CastHttpCodec.writeJsonResponse(
                                out,
                                429,
                                "Too Many Requests",
                                JSONObject().put("error", "locked").put("retryAfterMs", result.retryAfterMs),
                            )
                        }
                    }
                }

                req.method == "GET" && req.path == "/status" -> {
                    if (pairing.verifyBearer(req.bearerToken()) == null) {
                        CastHttpCodec.writeJsonResponse(out, 401, "Unauthorized", JSONObject().put("error", "unauthorized"))
                        return
                    }
                    CastHttpCodec.writeJsonResponse(out, 200, "OK", buildLiveStatus().toJson())
                }

                req.method == "POST" && req.path == "/command" -> {
                    val sender = pairing.verifyBearer(req.bearerToken())
                    if (sender == null) {
                        CastHttpCodec.writeJsonResponse(out, 401, "Unauthorized", JSONObject().put("error", "unauthorized"))
                        return
                    }
                    val body = parseJsonOrNull(req.body)
                    val command = body?.let { CastCommand.parse(it) }
                    if (command == null) {
                        CastHttpCodec.writeJsonResponse(out, 400, "Bad Request", JSONObject().put("error", "invalid_command"))
                        return
                    }
                    when (command) {
                        is CastCommand.VolumeDelta -> adjustTvVolume(command.delta)
                        is CastCommand.VolumeSet -> setTvVolume(command.level)
                        else -> mainHandler.post {
                            commandSeq++
                            pendingCommand = IncomingCommand(commandSeq, command, sender.name)
                        }
                    }
                    CastHttpCodec.writeJsonResponse(
                        out,
                        200,
                        "OK",
                        JSONObject().put("ok", true).put("status", buildLiveStatus().toJson()),
                    )
                }

                req.method == "POST" && req.path == "/signin/start" -> {
                    val resp = TvSignInRouter.handleStart(req, pairing, signInKeys)
                    CastHttpCodec.writeJsonResponse(out, resp.statusCode, resp.statusText, resp.body)
                }

                req.method == "POST" && req.path == "/signin/push" -> {
                    // LAN-only already enforced in acceptLoop via CastLanGuard; re-check explicitly for defense in depth.
                    if (!CastLanGuard.isLanAddress(client.inetAddress)) {
                        CastHttpCodec.writeJsonResponse(out, 403, "Forbidden", JSONObject().put("error", "lan_only"))
                        return
                    }
                    val resp = TvSignInRouter.handlePush(req, pairing, signInKeys) { plaintext ->
                        runCatching {
                            val imported = runBlocking { Account.importSession(plaintext) }
                            imported.name
                        }
                    }
                    if (resp.statusCode == 200) {
                        val accountName = resp.body.optString("name", "").ifBlank { str(R.string.app_account_fallback_name) }
                        pairing.cancelChallenge()
                        signInKeys.closeWindow()
                        mainHandler.post {
                            signInKeyFingerprint = null
                            activeChallenge = null
                            signInDialogOpen = false
                            signInAwaitingSession = false
                            signInSeq++
                            signInSuccessEvent = SignInSuccessEvent(signInSeq, accountName)
                        }
                    } else if (signInDialogOpen) {
                        val fresh = pairing.startChallenge(requesterName = null, forceNew = true)
                        val freshFingerprint = signInKeys.openWindow() // the used key is gone; the QR needs a new one
                        mainHandler.post {
                            activeChallenge = fresh
                            signInKeyFingerprint = freshFingerprint
                            signInAwaitingSession = false
                        }
                    }
                    CastHttpCodec.writeJsonResponse(out, resp.statusCode, resp.statusText, resp.body)
                }

                else -> {
                    CastHttpCodec.writeJsonResponse(out, 404, "Not Found", JSONObject().put("error", "not_found"))
                }
            }
        } catch (_: Exception) {
            // Peer closed or timed out mid-request.
        } finally {
            runCatching { client.close() }
        }
    }

    private fun buildLiveStatus(): CastTvStatus {
        val base = currentStatus
        val audio = appContext?.getSystemService(AudioManager::class.java)
        val vol = audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: base.volume
        val maxVol = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: base.maxVolume
        return base.copy(
            tvId = tvId,
            tvName = tvName,
            volume = vol,
            maxVolume = maxVol,
        )
    }

    private fun adjustTvVolume(delta: Int) {
        val audio = appContext?.getSystemService(AudioManager::class.java) ?: return
        val dir = if (delta > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        runCatching {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
        }
    }

    private fun setTvVolume(level: Int) {
        val audio = appContext?.getSystemService(AudioManager::class.java) ?: return
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        runCatching {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, level.coerceIn(0, max), AudioManager.FLAG_SHOW_UI)
        }
    }

    private fun registerNsd(context: Context, port: Int) {
        val manager = context.getSystemService(NsdManager::class.java) ?: return
        nsdManager = manager
        val info = NsdServiceInfo().apply {
            serviceName = "Skipii-${tvName.take(28)}"
            serviceType = CastProtocol.SERVICE_TYPE
            setPort(port)
            setAttribute("id", tvId)
            setAttribute("name", tvName.take(40))
            setAttribute("ver", CastProtocol.PROTOCOL_VERSION.toString())
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(nsdServiceInfo: NsdServiceInfo) {
                AppLog.i(TAG, "NSD registered: ${nsdServiceInfo.serviceName} on port $port")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                AppLog.w(TAG, "NSD registration failed (code $errorCode)")
            }

            override fun onServiceUnregistered(arg0: NsdServiceInfo) {
                AppLog.i(TAG, "NSD unregistered")
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                AppLog.w(TAG, "NSD unregistration failed (code $errorCode)")
            }
        }
        registrationListener = listener
        runCatching {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            AppLog.w(TAG, "NSD registerService threw: ${it.javaClass.simpleName}")
            registrationListener = null
        }
    }

    private fun unregisterNsd() {
        val manager = nsdManager
        val listener = registrationListener
        registrationListener = null
        if (manager != null && listener != null) {
            runCatching { manager.unregisterService(listener) }
        }
    }

    private fun acquireMulticastLock(context: Context) {
        runCatching {
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java) ?: return
            val lock = wifi.createMulticastLock("SkipiiTvCastHost").apply { setReferenceCounted(false) }
            lock.acquire()
            multicastLock = lock
        }
    }

    private fun releaseMulticastLock() {
        runCatching { multicastLock?.takeIf { it.isHeld }?.release() }
        multicastLock = null
    }

    private fun resolveFriendlyTvName(context: Context): String {
        val globalName = runCatching {
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        }.getOrNull()
        val raw = globalName?.takeIf { it.isNotBlank() } ?: Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android TV"
        return CastProtocol.sanitizeName(raw, "Android TV")
    }

    /**
     * Picks the TV's active Wi-Fi/Ethernet LAN IPv4 address for the backup QR code.
     * Queries ConnectivityManager LinkProperties first so virtual/Wi-Fi-Direct interfaces (like p2p0 on Sony TVs)
     * never shadow the real wlan0/eth0 LAN address.
     */
    private fun resolveLanIpv4(): String? {
        val ctx = appContext
        if (ctx != null) {
            runCatching {
                val cm = ctx.getSystemService(ConnectivityManager::class.java)
                val networks = buildList {
                    cm?.activeNetwork?.let { add(it) }
                    @Suppress("DEPRECATION")
                    cm?.allNetworks?.forEach { if (it !in this) add(it) }
                }
                for (net in networks) {
                    val caps = cm?.getNetworkCapabilities(net) ?: continue
                    val isLan = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    if (!isLan) continue
                    val lp = cm.getLinkProperties(net) ?: continue
                    val ipv4 = lp.linkAddresses
                        .map { it.address }
                        .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && CastLanGuard.isLanAddress(it) }
                        ?.hostAddress
                    if (!ipv4.isNullOrBlank()) return ipv4
                }
            }
        }
        return runCatching {
            val preferred = mutableListOf<String>()
            val fallback = mutableListOf<String>()
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val ifaceName = nif.name.orEmpty().lowercase()
                val isPrimaryLan = ifaceName.startsWith("wlan") || ifaceName.startsWith("eth")
                val isVirtual = ifaceName.startsWith("p2p") || ifaceName.startsWith("dummy") || ifaceName.startsWith("rmnet")
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && CastLanGuard.isLanAddress(addr)) {
                        val ip = addr.hostAddress ?: continue
                        if (isPrimaryLan) preferred.add(ip) else if (!isVirtual) fallback.add(ip)
                    }
                }
            }
            preferred.firstOrNull() ?: fallback.firstOrNull()
        }.getOrNull()
    }

    private fun parseJsonOrEmpty(raw: String): JSONObject = parseJsonOrNull(raw) ?: JSONObject()

    private fun parseJsonOrNull(raw: String): JSONObject? =
        if (raw.isBlank()) null else runCatching { JSONObject(raw) }.getOrNull()
}

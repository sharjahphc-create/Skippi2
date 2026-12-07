package com.decio.skipii

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Phone-side discovery, 4-digit pairing, and LAN remote client for "Play on TV".
 * Discovers `_skipii._tcp.` services on Wi-Fi / Ethernet via [NsdManager], stores paired bearer tokens
 * encrypted in [SecureStore], and talks to the TV's local listener over short-timeout LAN HTTP calls.
 */
object TvCastClient {
    private const val TAG = "SkipiiCastClient"
    private const val PREF_CLIENT_ID = "phone_client_id"
    private const val PREF_TOKENS = "tv_tokens"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val discoveryLock = Any()
    private val resolveExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "SkipiiCastResolve").apply { isDaemon = true } }

    // Short LAN timeouts so an asleep or closed TV fails fast with a clear message instead of hanging the sheet.
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(2_500, TimeUnit.MILLISECONDS)
        .readTimeout(3_500, TimeUnit.MILLISECONDS)
        .writeTimeout(3_500, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private var appContext: Context? = null
    private var store: SecureStore? = null
    private var clientId: String = ""
    private var deviceName: String = "Phone"
    private var savedTokens: MutableMap<String, String> = LinkedHashMap()

    private var nsdManager: NsdManager? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    // Legacy (<API 34) NsdManager only allows one resolveService call at a time; queue avoids FAILURE_ALREADY_ACTIVE.
    private val legacyResolveQueue = ArrayDeque<NsdServiceInfo>()
    private var legacyResolving = false
    private val api34Callbacks = LinkedHashMap<String, Any>()

    var hasLan: Boolean by mutableStateOf(true)
        private set

    var scanning: Boolean by mutableStateOf(false)
        private set

    var discoveredTvs: List<DiscoveredTv> by mutableStateOf(emptyList())
        private set

    var pairedTvIds: Set<String> by mutableStateOf(emptySet())
        private set

    var connectedTv: DiscoveredTv? by mutableStateOf(null)
        private set

    var remoteStatus: CastTvStatus? by mutableStateOf(null)
        private set

    /** The TV currently awaiting a 4-digit pairing code from the user. */
    var pairingTarget: DiscoveredTv? by mutableStateOf(null)
        private set

    var errorMessage: String? by mutableStateOf(null)

    var busy: Boolean by mutableStateOf(false)
        private set

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        val secure = SecureStore(app, "tv_cast_client")
        store = secure
        clientId = secure.get(PREF_CLIENT_ID)?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString().also {
            secure.put(PREF_CLIENT_ID, it)
        }
        deviceName = CastProtocol.sanitizeName(Build.MODEL, "Phone")
        loadTokens(secure.get(PREF_TOKENS))
    }

    fun isPaired(tvId: String): Boolean = tvId in pairedTvIds

    fun hasLanConnection(context: Context? = appContext): Boolean {
        val ctx = context ?: return false
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun startDiscovery(context: Context) {
        val app = context.applicationContext
        if (appContext == null) init(app)
        val lanOk = hasLanConnection(app)
        mainHandler.post {
            hasLan = lanOk
            errorMessage = null
        }
        if (!lanOk) {
            stopDiscovery()
            return
        }
        synchronized(discoveryLock) {
            if (discoveryListener != null) return
            val manager = app.getSystemService(NsdManager::class.java) ?: return
            nsdManager = manager
            acquireMulticastLock(app)
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {
                    AppLog.i(TAG, "NSD discovery started for $regType")
                    mainHandler.post { scanning = true }
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (!serviceInfo.serviceType.startsWith("_skipii._tcp")) return
                    resolveDiscoveredService(manager, serviceInfo)
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                    val lostName = serviceInfo.serviceName
                    cancelApi34Callback(manager, lostName)
                    mainHandler.post {
                        discoveredTvs = discoveredTvs.filterNot { it.serviceName == lostName }
                        if (connectedTv?.serviceName == lostName) {
                            // Keep connectedTv visible until a command fails or user disconnects, but refresh list.
                        }
                    }
                }

                override fun onDiscoveryStopped(serviceType: String) {
                    mainHandler.post { scanning = false }
                }

                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    AppLog.w(TAG, "NSD startDiscovery failed (code $errorCode)")
                    stopDiscovery()
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                    mainHandler.post { scanning = false }
                }
            }
            discoveryListener = listener
            runCatching {
                manager.discoverServices(CastProtocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            }.onFailure {
                AppLog.w(TAG, "discoverServices threw: ${it.javaClass.simpleName}")
                discoveryListener = null
                releaseMulticastLock()
            }
        }
    }

    fun stopDiscovery() {
        synchronized(discoveryLock) {
            val manager = nsdManager
            val listener = discoveryListener
            discoveryListener = null
            if (manager != null && listener != null) {
                runCatching { manager.stopServiceDiscovery(listener) }
            }
            if (manager != null) clearAllApi34Callbacks(manager)
            legacyResolveQueue.clear()
            legacyResolving = false
            releaseMulticastLock()
            mainHandler.post { scanning = false }
        }
    }

    fun restartDiscovery(context: Context) {
        stopDiscovery()
        mainHandler.post { discoveredTvs = emptyList() }
        startDiscovery(context)
    }

    fun disconnect() {
        connectedTv = null
        remoteStatus = null
        pairingTarget = null
        errorMessage = null
    }

    fun cancelPairing() {
        pairingTarget = null
        errorMessage = null
    }

    fun forgetTv(tvId: String) {
        savedTokens.remove(tvId)
        persistTokens()
        if (connectedTv?.id == tvId) {
            connectedTv = null
            remoteStatus = null
        }
        if (pairingTarget?.id == tvId) pairingTarget = null
    }

    /**
     * Connects to [tv]. If already paired, verifies the token via `/ping` and sets [connectedTv].
     * Otherwise calls `/pair/start` so the TV displays its 4-digit pairing code and enters [pairingTarget].
     */
    suspend fun selectTv(tv: DiscoveredTv): Boolean {
        if (!hasLanConnection()) {
            hasLan = false
            errorMessage = str(R.string.cast_no_lan_body)
            return false
        }
        busy = true
        errorMessage = null
        return try {
            val existingToken = savedTokens[tv.id]
            if (existingToken != null) {
                when (val ping = pingTv(tv, existingToken)) {
                    is ApiResult.Ok -> {
                        if (ping.json.optBoolean("paired", false)) {
                            connectedTv = tv
                            pairingTarget = null
                            fetchStatus()
                            return true
                        } else {
                            // TV forgot this phone (e.g. "Forget paired phones"); fall through to re-pair.
                            savedTokens.remove(tv.id)
                            persistTokens()
                        }
                    }
                    is ApiResult.NetworkError -> {
                        errorMessage = str(R.string.cast_tv_unreachable, tv.name)
                        return false
                    }
                    else -> Unit
                }
            }
            requestPairingCode(tv, forceNew = false)
            false
        } finally {
            busy = false
        }
    }

    /** Asks [tv] to display a 4-digit pairing code and enters the phone's code-entry state. */
    suspend fun requestPairingCode(tv: DiscoveredTv, forceNew: Boolean = false): Boolean {
        busy = true
        errorMessage = null
        return try {
            val payload = JSONObject()
                .put("deviceName", deviceName)
                .put("forceNew", forceNew)
            when (val res = postJson(tv, "/pair/start", payload, token = null)) {
                is ApiResult.Ok -> {
                    pairingTarget = tv
                    true
                }
                is ApiResult.HttpError -> {
                    errorMessage = if (res.code == 429) {
                        str(R.string.cast_pair_locked)
                    } else {
                        str(R.string.cast_tv_unreachable, tv.name)
                    }
                    false
                }
                is ApiResult.NetworkError -> {
                    errorMessage = str(R.string.cast_tv_unreachable, tv.name)
                    false
                }
            }
        } finally {
            busy = false
        }
    }

    /** Submits the 4-digit code shown on [tv]. On success saves the bearer token and connects. */
    suspend fun confirmPairing(tv: DiscoveredTv, code: String): Boolean {
        val clean = code.filter { it.isDigit() }.take(4)
        if (clean.length != 4) {
            errorMessage = str(R.string.cast_pair_wrong_code)
            return false
        }
        busy = true
        errorMessage = null
        return try {
            val payload = JSONObject()
                .put("code", clean)
                .put("clientId", clientId)
                .put("deviceName", deviceName)
            when (val res = postJson(tv, "/pair/confirm", payload, token = null)) {
                is ApiResult.Ok -> {
                    val token = res.json.optString("token", "")
                    if (token.length < 32) {
                        errorMessage = str(R.string.cast_pair_wrong_code)
                        false
                    } else {
                        val resolvedId = res.json.optString("tvId", tv.id).ifBlank { tv.id }
                        val resolvedTv = tv.copy(id = resolvedId)
                        savedTokens[resolvedId] = token
                        persistTokens()
                        pairingTarget = null
                        connectedTv = resolvedTv
                        fetchStatus()
                        true
                    }
                }
                is ApiResult.HttpError -> {
                    errorMessage = when (res.code) {
                        403 -> str(R.string.cast_pair_wrong_code)
                        410 -> str(R.string.cast_pair_expired)
                        429 -> str(R.string.cast_pair_locked)
                        else -> str(R.string.cast_tv_unreachable, tv.name)
                    }
                    false
                }
                is ApiResult.NetworkError -> {
                    errorMessage = str(R.string.cast_tv_unreachable, tv.name)
                    false
                }
            }
        } finally {
            busy = false
        }
    }

    suspend fun fetchStatus(): CastTvStatus? {
        val tv = connectedTv ?: return null
        val token = savedTokens[tv.id] ?: return null
        return when (val res = getJson(tv, "/status", token)) {
            is ApiResult.Ok -> {
                val parsed = CastTvStatus.fromJson(res.json)
                remoteStatus = parsed
                parsed
            }
            is ApiResult.HttpError -> {
                if (res.code == 401) handleUnauthorized(tv)
                null
            }
            is ApiResult.NetworkError -> {
                errorMessage = str(R.string.cast_tv_unreachable, tv.name)
                null
            }
        }
    }

    suspend fun sendPlay(video: VideoItem, startPositionMs: Long): Boolean =
        sendCommand(
            CastCommand.Play(
                videoId = video.id,
                positionMs = startPositionMs.coerceAtLeast(0L),
                title = video.title,
                channel = video.channel,
                thumbnail = video.thumbnail,
            ),
        )

    suspend fun sendPlayPause(): Boolean = sendCommand(CastCommand.PlayPause)
    suspend fun sendSeek(positionMs: Long): Boolean = sendCommand(CastCommand.Seek(positionMs.coerceAtLeast(0L)))
    suspend fun sendSeekDelta(deltaMs: Long): Boolean = sendCommand(CastCommand.SeekDelta(deltaMs))
    suspend fun sendVolumeDelta(delta: Int): Boolean = sendCommand(CastCommand.VolumeDelta(delta))
    suspend fun sendSearch(query: String): Boolean {
        val clean = CastProtocol.sanitizeQuery(query) ?: return false
        return sendCommand(CastCommand.Search(clean))
    }

    sealed interface SignInPushResult {
        data class Success(val tvName: String, val accountName: String) : SignInPushResult
        data class Error(val message: String) : SignInPushResult
    }

    /**
     * Completes 4-digit pairing with [tv] using [code] and immediately transfers [sessionJson]
     * encrypted with an ephemeral ECDH P-256 + HKDF-SHA256 + AES-256-GCM key.
     * Used by both manual 4-digit code entry and scanned QR codes. Never logs cookies, tokens, or keys.
     */
    suspend fun confirmPairingAndPushSignIn(
        tv: DiscoveredTv,
        code: String,
        sessionJson: String,
    ): SignInPushResult {
        if (!hasLanConnection()) {
            hasLan = false
            val msg = str(R.string.cast_no_lan_body)
            errorMessage = msg
            return SignInPushResult.Error(msg)
        }
        val paired = confirmPairing(tv, code)
        if (!paired) {
            return SignInPushResult.Error(errorMessage ?: str(R.string.cast_pair_wrong_code))
        }
        val targetTv = connectedTv ?: tv
        return pushSignInToTv(targetTv, sessionJson)
    }

    /**
     * Calls `POST /signin/start` on a paired [tv], encrypts [sessionJson] with the TV's ephemeral
     * P-256 public key via ECDH + HKDF-SHA256 + AES-256-GCM, and sends it to `POST /signin/push`.
     */
    suspend fun pushSignInToTv(tv: DiscoveredTv, sessionJson: String): SignInPushResult {
        val token = savedTokens[tv.id]
        if (token == null) {
            val msg = str(R.string.cast_unauthorized, tv.name)
            errorMessage = msg
            return SignInPushResult.Error(msg)
        }
        busy = true
        errorMessage = null
        return try {
            val startRes = postJson(tv, "/signin/start", JSONObject(), token)
            val tvPublicKey = when (startRes) {
                is ApiResult.Ok -> startRes.json.optString("tvPublicKey", "").trim()
                is ApiResult.HttpError -> {
                    if (startRes.code == 401) handleUnauthorized(tv)
                    val msg = if (startRes.code == 401) {
                        str(R.string.cast_unauthorized, tv.name)
                    } else {
                        str(R.string.tv_signin_push_failed)
                    }
                    errorMessage = msg
                    return SignInPushResult.Error(msg)
                }
                is ApiResult.NetworkError -> {
                    val msg = str(R.string.cast_tv_unreachable, tv.name)
                    errorMessage = msg
                    return SignInPushResult.Error(msg)
                }
            }
            if (tvPublicKey.isEmpty()) {
                val msg = str(R.string.tv_signin_push_failed)
                errorMessage = msg
                return SignInPushResult.Error(msg)
            }

            val encrypted = withContext(Dispatchers.Default) {
                runCatching { TvSignInCrypto.encryptForTv(tvPublicKey, sessionJson) }.getOrNull()
            } ?: run {
                val msg = str(R.string.tv_signin_push_failed)
                errorMessage = msg
                return SignInPushResult.Error(msg)
            }

            when (val pushRes = postJson(tv, "/signin/push", encrypted.toJson(), token, readTimeoutMs = 10_000L)) {
                is ApiResult.Ok -> {
                    val name = pushRes.json.optString("name", "").ifBlank {
                        Account.profile?.name ?: str(R.string.app_account_fallback_name)
                    }
                    SignInPushResult.Success(tv.name, name)
                }
                is ApiResult.HttpError -> {
                    val msg = when (pushRes.code) {
                        401 -> {
                            handleUnauthorized(tv)
                            str(R.string.cast_unauthorized, tv.name)
                        }
                        410 -> str(R.string.cast_pair_expired)
                        429 -> str(R.string.cast_pair_locked)
                        else -> str(R.string.tv_signin_push_failed)
                    }
                    errorMessage = msg
                    SignInPushResult.Error(msg)
                }
                is ApiResult.NetworkError -> {
                    val msg = str(R.string.cast_tv_unreachable, tv.name)
                    errorMessage = msg
                    SignInPushResult.Error(msg)
                }
            }
        } finally {
            busy = false
        }
    }

    private suspend fun sendCommand(command: CastCommand): Boolean {
        val tv = connectedTv ?: return false
        val token = savedTokens[tv.id]
        if (token == null) {
            handleUnauthorized(tv)
            return false
        }
        errorMessage = null
        return when (val res = postJson(tv, "/command", command.toJson(), token)) {
            is ApiResult.Ok -> {
                res.json.optJSONObject("status")?.let { remoteStatus = CastTvStatus.fromJson(it) }
                true
            }
            is ApiResult.HttpError -> {
                if (res.code == 401) {
                    handleUnauthorized(tv)
                } else {
                    errorMessage = str(R.string.cast_tv_unreachable, tv.name)
                }
                false
            }
            is ApiResult.NetworkError -> {
                errorMessage = str(R.string.cast_tv_unreachable, tv.name)
                false
            }
        }
    }

    private fun handleUnauthorized(tv: DiscoveredTv) {
        savedTokens.remove(tv.id)
        persistTokens()
        connectedTv = null
        remoteStatus = null
        errorMessage = str(R.string.cast_unauthorized, tv.name)
    }

    private sealed interface ApiResult {
        data class Ok(val json: JSONObject) : ApiResult
        data class HttpError(val code: Int, val body: JSONObject?) : ApiResult
        data object NetworkError : ApiResult
    }

    private suspend fun pingTv(tv: DiscoveredTv, token: String?): ApiResult =
        getJson(tv, "/ping", token)

    private suspend fun getJson(tv: DiscoveredTv, path: String, token: String?): ApiResult = withContext(Dispatchers.IO) {
        val url = buildLanUrl(tv, path) ?: return@withContext ApiResult.NetworkError
        val builder = Request.Builder().url(url).get()
        if (token != null) builder.header("Authorization", "Bearer $token")
        executeJson(builder.build())
    }

    private suspend fun postJson(
        tv: DiscoveredTv,
        path: String,
        payload: JSONObject,
        token: String?,
        readTimeoutMs: Long? = null,
    ): ApiResult = withContext(Dispatchers.IO) {
        val url = buildLanUrl(tv, path) ?: return@withContext ApiResult.NetworkError
        val builder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA))
        if (token != null) builder.header("Authorization", "Bearer $token")
        executeJson(builder.build(), readTimeoutMs)
    }

    private fun executeJson(request: Request, readTimeoutMs: Long? = null): ApiResult {
        val client = if (readTimeoutMs != null) {
            http.newBuilder().readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS).build()
        } else {
            http
        }
        return try {
            client.newCall(request).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrNull()
                if (resp.isSuccessful && json != null) {
                    ApiResult.Ok(json)
                } else {
                    ApiResult.HttpError(resp.code, json)
                }
            }
        } catch (_: IOException) {
            ApiResult.NetworkError
        } catch (_: Exception) {
            ApiResult.NetworkError
        }
    }

    private fun buildLanUrl(tv: DiscoveredTv, path: String): String? {
        val addr = runCatching { InetAddress.getByName(tv.host) }.getOrNull() ?: return null
        if (!CastLanGuard.isLanAddress(addr)) return null
        val hostPart = if (tv.host.contains(':')) "[${tv.host}]" else tv.host
        return "http://$hostPart:${tv.port}$path"
    }

    private fun resolveDiscoveredService(manager: NsdManager, info: NsdServiceInfo) {
        if (Build.VERSION.SDK_INT >= 34) {
            Api34NsdResolver.register(manager, info, api34Callbacks, resolveExecutor, ::onServiceResolved)
        } else {
            synchronized(discoveryLock) {
                legacyResolveQueue.addLast(info)
                pumpLegacyResolveQueue(manager)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun pumpLegacyResolveQueue(manager: NsdManager) {
        if (legacyResolving || legacyResolveQueue.isEmpty()) return
        val next = legacyResolveQueue.removeFirst()
        legacyResolving = true
        runCatching {
            manager.resolveService(
                next,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        synchronized(discoveryLock) {
                            legacyResolving = false
                            pumpLegacyResolveQueue(manager)
                        }
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val host = serviceInfo.host
                        if (host != null) onServiceResolved(serviceInfo, listOf(host))
                        synchronized(discoveryLock) {
                            legacyResolving = false
                            pumpLegacyResolveQueue(manager)
                        }
                    }
                },
            )
        }.onFailure {
            synchronized(discoveryLock) {
                legacyResolving = false
                pumpLegacyResolveQueue(manager)
            }
        }
    }

    private fun onServiceResolved(info: NsdServiceInfo, addresses: List<InetAddress>) {
        // Prefer an IPv4 LAN address when both v4 and v6 are advertised (more reliable across home routers).
        val lanAddr = addresses.firstOrNull { it is Inet4Address && CastLanGuard.isLanAddress(it) }
            ?: addresses.firstOrNull { CastLanGuard.isLanAddress(it) }
            ?: return
        val host = lanAddr.hostAddress?.substringBefore('%') ?: return
        val port = info.port
        if (port !in 1..65535) return
        val attrs = info.attributes
        val id = attrs["id"]?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() } ?: info.serviceName
        val name = attrs["name"]?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }
            ?: info.serviceName.removePrefix("Skipii-").ifBlank { "Skipii TV" }
        val tv = DiscoveredTv(
            id = id,
            name = CastProtocol.sanitizeName(name, "Skipii TV"),
            host = host,
            port = port,
            serviceName = info.serviceName,
        )
        mainHandler.post {
            val updated = discoveredTvs.filterNot { it.id == tv.id || it.serviceName == tv.serviceName } + tv
            discoveredTvs = updated.sortedBy { it.name.lowercase() }
            // Keep active TV endpoint fresh if the TV restarted on a new ephemeral port.
            if (connectedTv?.id == tv.id) connectedTv = tv
            if (pairingTarget?.id == tv.id) pairingTarget = tv
        }
    }

    private fun cancelApi34Callback(manager: NsdManager, serviceName: String) {
        if (Build.VERSION.SDK_INT >= 34) {
            Api34NsdResolver.unregister(manager, serviceName, api34Callbacks)
        }
    }

    private fun clearAllApi34Callbacks(manager: NsdManager) {
        if (Build.VERSION.SDK_INT >= 34) {
            Api34NsdResolver.clearAll(manager, api34Callbacks)
        }
    }

    private fun acquireMulticastLock(context: Context) {
        runCatching {
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java) ?: return
            val lock = wifi.createMulticastLock("SkipiiTvCastClient").apply { setReferenceCounted(false) }
            lock.acquire()
            multicastLock = lock
        }
    }

    private fun releaseMulticastLock() {
        runCatching { multicastLock?.takeIf { it.isHeld }?.release() }
        multicastLock = null
    }

    private fun loadTokens(raw: String?) {
        savedTokens.clear()
        if (!raw.isNullOrBlank()) {
            runCatching {
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k)
                    if (k.isNotBlank() && v.length >= 32) savedTokens[k] = v
                }
            }
        }
        pairedTvIds = savedTokens.keys.toSet()
    }

    private fun persistTokens() {
        pairedTvIds = savedTokens.keys.toSet()
        val obj = JSONObject()
        savedTokens.forEach { (k, v) -> obj.put(k, v) }
        store?.put(PREF_TOKENS, obj.toString())
    }
}

/**
 * Isolated behind a separate class so Android 7–13 never loads the API 34 `ServiceInfoCallback` interface
 * during `TvCastClient` initialization (see CLAUDE.md 0.6.19 NoClassDefFoundError note).
 */
@RequiresApi(34)
private object Api34NsdResolver {
    fun register(
        manager: NsdManager,
        info: NsdServiceInfo,
        registry: MutableMap<String, Any>,
        executor: java.util.concurrent.Executor,
        onResolved: (NsdServiceInfo, List<InetAddress>) -> Unit,
    ) {
        val key = info.serviceName
        synchronized(registry) {
            if (registry.containsKey(key)) return
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    synchronized(registry) { registry.remove(key) }
                }

                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                    onResolved(serviceInfo, serviceInfo.hostAddresses)
                }

                override fun onServiceLost() {
                    synchronized(registry) { registry.remove(key) }
                }

                override fun onServiceInfoCallbackUnregistered() = Unit
            }
            registry[key] = cb
            runCatching { manager.registerServiceInfoCallback(info, executor, cb) }
                .onFailure { synchronized(registry) { registry.remove(key) } }
        }
    }

    fun unregister(manager: NsdManager, serviceName: String, registry: MutableMap<String, Any>) {
        val cb = synchronized(registry) { registry.remove(serviceName) } as? NsdManager.ServiceInfoCallback ?: return
        runCatching { manager.unregisterServiceInfoCallback(cb) }
    }

    fun clearAll(manager: NsdManager, registry: MutableMap<String, Any>) {
        val all = synchronized(registry) {
            val copy = registry.values.toList()
            registry.clear()
            copy
        }
        all.forEach { cb ->
            (cb as? NsdManager.ServiceInfoCallback)?.let { runCatching { manager.unregisterServiceInfoCallback(it) } }
        }
    }
}

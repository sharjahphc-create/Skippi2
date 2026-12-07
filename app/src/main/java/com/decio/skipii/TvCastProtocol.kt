package com.decio.skipii

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/**
 * Wire protocol, LAN address guard, and 4-digit pairing state machine for Phone-to-TV "Play on TV".
 * Kept free of Android framework classes so every security boundary and edge case runs directly in JVM unit tests.
 */
object CastProtocol {
    const val SERVICE_TYPE = "_skipii._tcp."
    const val PROTOCOL_VERSION = 1
    // 64 KB cap allows encrypted YouTube session cookies in POST /signin/push while staying bounded against DoS.
    const val MAX_REQUEST_BYTES = 64 * 1024
    const val MAX_HEADER_LINE_BYTES = 1024
    const val MAX_HEADERS = 32
    const val MAX_SEARCH_QUERY_LEN = 200
    const val MAX_DEVICE_NAME_LEN = 64
    const val PAIRING_CODE_TTL_MS = 120_000L
    const val MAX_PAIR_ATTEMPTS = 5
    const val LOCKOUT_DURATION_MS = 60_000L

    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,20}$")

    fun isValidVideoId(id: String): Boolean = VIDEO_ID_REGEX.matches(id)

    fun sanitizeName(raw: String?, fallback: String = "Phone"): String =
        raw?.trim()?.replace(Regex("[\\p{Cntrl}]"), "")?.take(MAX_DEVICE_NAME_LEN)?.ifBlank { null } ?: fallback

    fun sanitizeQuery(raw: String?): String? =
        raw?.trim()?.replace(Regex("[\\p{Cntrl}]"), " ")?.take(MAX_SEARCH_QUERY_LEN)?.ifBlank { null }
}

/**
 * Restricts accepted sockets to private LAN / link-local / loopback addresses so an exposed interface
 * or port-forwarded router can never control the TV from the public internet.
 */
object CastLanGuard {
    fun isLanAddress(address: InetAddress?): Boolean {
        if (address == null) return false
        if (address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress) return true
        return when (address) {
            is Inet4Address -> isPrivateIpv4(address.address)
            is Inet6Address -> isPrivateIpv6(address.address)
            else -> false
        }
    }

    private fun isPrivateIpv4(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return when {
            b0 == 10 -> true // 10.0.0.0/8
            b0 == 172 && b1 in 16..31 -> true // 172.16.0.0/12
            b0 == 192 && b1 == 168 -> true // 192.168.0.0/16
            b0 == 169 && b1 == 254 -> true // 169.254.0.0/16 link-local
            b0 == 127 -> true // loopback
            else -> false
        }
    }

    private fun isPrivateIpv6(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        // IPv6 Unique Local Address (fc00::/7) or Link-Local (fe80::/10)
        if ((b0 and 0xFE) == 0xFC) return true
        if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true
        // IPv4-mapped IPv6 (::ffff:a.b.c.d)
        val isIpv4Mapped = (0 until 10).all { bytes[it].toInt() == 0 } &&
            (bytes[10].toInt() and 0xFF) == 0xFF &&
            (bytes[11].toInt() and 0xFF) == 0xFF
        if (isIpv4Mapped) {
            return isPrivateIpv4(bytes.copyOfRange(12, 16))
        }
        return false
    }
}

data class PairedClient(
    val clientId: String,
    val name: String,
    val tokenHashHex: String,
    val pairedAtMs: Long,
)

data class PairingChallenge(
    val code: String,
    val requesterName: String?,
    val createdAtMs: Long,
    val expiresAtMs: Long,
)

sealed interface PairConfirmResult {
    data class Paired(val token: String, val client: PairedClient) : PairConfirmResult
    data object InvalidCode : PairConfirmResult
    data object Expired : PairConfirmResult
    data class LockedOut(val retryAfterMs: Long) : PairConfirmResult
}

/**
 * Manages 4-digit TV pairing codes, brute-force lockout, and SHA-256 hashed bearer tokens.
 * Tokens are stored hashed so even reading the TV's local state cannot replay raw tokens.
 */
class CastPairingManager(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val random: SecureRandom = SecureRandom(),
) {
    private val lock = Any()
    private val clients = LinkedHashMap<String, PairedClient>()
    private var challenge: PairingChallenge? = null
    private var failedAttempts = 0
    private var lockedUntilMs = 0L

    fun loadPersisted(json: String?) = synchronized(lock) {
        clients.clear()
        if (json.isNullOrBlank()) return@synchronized
        runCatching {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                val hash = obj.optString("hash").takeIf { it.length == 64 } ?: continue
                clients[id] = PairedClient(
                    clientId = id,
                    name = CastProtocol.sanitizeName(obj.optString("name")),
                    tokenHashHex = hash,
                    pairedAtMs = obj.optLong("at", 0L),
                )
            }
        }
    }

    fun exportPersisted(): String = synchronized(lock) {
        val arr = JSONArray()
        clients.values.forEach { c ->
            arr.put(
                JSONObject()
                    .put("id", c.clientId)
                    .put("name", c.name)
                    .put("hash", c.tokenHashHex)
                    .put("at", c.pairedAtMs),
            )
        }
        arr.toString()
    }

    fun pairedClients(): List<PairedClient> = synchronized(lock) { clients.values.toList() }

    fun currentChallenge(): PairingChallenge? = synchronized(lock) {
        val active = challenge ?: return@synchronized null
        if (clock() >= active.expiresAtMs) {
            challenge = null
            null
        } else {
            active
        }
    }

    fun lockoutRemainingMs(): Long = synchronized(lock) {
        (lockedUntilMs - clock()).coerceAtLeast(0L)
    }

    /** Starts or refreshes a 4-digit pairing challenge. Returns null if currently locked out. */
    fun startChallenge(requesterName: String? = null, forceNew: Boolean = false): PairingChallenge? = synchronized(lock) {
        val now = clock()
        if (now < lockedUntilMs) return@synchronized null
        val existing = challenge
        if (!forceNew && existing != null && now < existing.expiresAtMs) {
            // Keep the currently visible code on the TV screen so a duplicate tap doesn't invalidate what the user is typing.
            val updated = if (requesterName != null && existing.requesterName == null) {
                existing.copy(requesterName = CastProtocol.sanitizeName(requesterName))
            } else {
                existing
            }
            challenge = updated
            return@synchronized updated
        }
        val code = String.format(Locale.US, "%04d", random.nextInt(10_000))
        val fresh = PairingChallenge(
            code = code,
            requesterName = requesterName?.let { CastProtocol.sanitizeName(it) },
            createdAtMs = now,
            expiresAtMs = now + CastProtocol.PAIRING_CODE_TTL_MS,
        )
        challenge = fresh
        fresh
    }

    fun cancelChallenge() = synchronized(lock) {
        challenge = null
    }

    fun confirmPairing(code: String, clientId: String, deviceName: String?): PairConfirmResult = synchronized(lock) {
        val now = clock()
        if (now < lockedUntilMs) {
            return@synchronized PairConfirmResult.LockedOut(lockedUntilMs - now)
        }
        val active = challenge
        if (active == null || now >= active.expiresAtMs) {
            challenge = null
            return@synchronized PairConfirmResult.Expired
        }
        val cleanedCode = code.trim()
        val matches = cleanedCode.length == 4 &&
            MessageDigest.isEqual(
                cleanedCode.toByteArray(Charsets.UTF_8),
                active.code.toByteArray(Charsets.UTF_8),
            )
        if (!matches) {
            failedAttempts++
            if (failedAttempts >= CastProtocol.MAX_PAIR_ATTEMPTS) {
                // Invalidate the code and impose a cooldown so 4-digit codes cannot be brute-forced on a shared LAN.
                challenge = null
                failedAttempts = 0
                lockedUntilMs = now + CastProtocol.LOCKOUT_DURATION_MS
                return@synchronized PairConfirmResult.LockedOut(CastProtocol.LOCKOUT_DURATION_MS)
            }
            return@synchronized PairConfirmResult.InvalidCode
        }

        // Valid code: consume challenge immediately (one-time use) and mint a 256-bit bearer token.
        challenge = null
        failedAttempts = 0
        val rawToken = randomHex(32)
        val cleanId = clientId.trim().take(64).ifBlank { randomHex(8) }
        val client = PairedClient(
            clientId = cleanId,
            name = CastProtocol.sanitizeName(deviceName),
            tokenHashHex = sha256Hex(rawToken),
            pairedAtMs = now,
        )
        clients[cleanId] = client
        PairConfirmResult.Paired(token = rawToken, client = client)
    }

    fun verifyBearer(token: String?): PairedClient? = synchronized(lock) {
        if (token.isNullOrBlank() || token.length < 32) return@synchronized null
        val candidateHash = sha256Hex(token).toByteArray(Charsets.UTF_8)
        var matched: PairedClient? = null
        // Check all entries in constant time to avoid leaking whether any given prefix exists.
        for (client in clients.values) {
            val expected = client.tokenHashHex.toByteArray(Charsets.UTF_8)
            if (MessageDigest.isEqual(candidateHash, expected)) {
                matched = client
            }
        }
        matched
    }

    fun unpair(clientId: String): Boolean = synchronized(lock) {
        clients.remove(clientId) != null
    }

    fun unpairAll() = synchronized(lock) {
        clients.clear()
        challenge = null
    }

    private fun randomHex(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        return bytes.toHex()
    }

    companion object {
        fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.toHex()
        }

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(Locale.US, it) }
    }
}

data class DiscoveredTv(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val serviceName: String,
)

data class CastTvStatus(
    val tvId: String = "",
    val tvName: String = "",
    val videoId: String? = null,
    val title: String = "",
    val channel: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Int = 0,
    val maxVolume: Int = 15,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("tvId", tvId)
        .put("tvName", tvName)
        .put("videoId", videoId ?: JSONObject.NULL)
        .put("title", title)
        .put("channel", channel)
        .put("isPlaying", isPlaying)
        .put("positionMs", positionMs)
        .put("durationMs", durationMs)
        .put("volume", volume)
        .put("maxVolume", maxVolume)

    companion object {
        fun fromJson(obj: JSONObject): CastTvStatus = CastTvStatus(
            tvId = obj.optString("tvId", ""),
            tvName = obj.optString("tvName", ""),
            videoId = obj.optString("videoId", "").takeIf { it.isNotBlank() && it != "null" },
            title = obj.optString("title", ""),
            channel = obj.optString("channel", ""),
            isPlaying = obj.optBoolean("isPlaying", false),
            positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
            durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
            volume = obj.optInt("volume", 0).coerceAtLeast(0),
            maxVolume = obj.optInt("maxVolume", 15).coerceAtLeast(1),
        )
    }
}

sealed interface CastCommand {
    data class Play(
        val videoId: String,
        val positionMs: Long,
        val title: String = "",
        val channel: String = "",
        val thumbnail: String? = null,
    ) : CastCommand

    data object PlayPause : CastCommand
    data class SetPlaying(val playing: Boolean) : CastCommand
    data class Seek(val positionMs: Long) : CastCommand
    data class SeekDelta(val deltaMs: Long) : CastCommand
    data class VolumeDelta(val delta: Int) : CastCommand
    data class VolumeSet(val level: Int) : CastCommand
    data class Search(val query: String) : CastCommand

    fun toJson(): JSONObject = when (this) {
        is Play -> JSONObject()
            .put("type", "play")
            .put("videoId", videoId)
            .put("positionMs", positionMs.coerceAtLeast(0L))
            .put("title", title)
            .put("channel", channel)
            .put("thumbnail", thumbnail ?: JSONObject.NULL)
        PlayPause -> JSONObject().put("type", "play_pause")
        is SetPlaying -> JSONObject().put("type", "set_playing").put("playing", playing)
        is Seek -> JSONObject().put("type", "seek").put("positionMs", positionMs.coerceAtLeast(0L))
        is SeekDelta -> JSONObject().put("type", "seek_delta").put("deltaMs", deltaMs)
        is VolumeDelta -> JSONObject().put("type", "volume_delta").put("delta", delta.coerceIn(-1, 1))
        is VolumeSet -> JSONObject().put("type", "volume_set").put("level", level.coerceAtLeast(0))
        is Search -> JSONObject().put("type", "search").put("query", query)
    }

    companion object {
        fun parse(obj: JSONObject): CastCommand? {
            return when (obj.optString("type")) {
                "play" -> {
                    val id = obj.optString("videoId").trim()
                    if (!CastProtocol.isValidVideoId(id)) return null
                    val pos = obj.optLong("positionMs", 0L).coerceAtLeast(0L)
                    val title = obj.optString("title", "").take(200)
                    val channel = obj.optString("channel", "").take(120)
                    val thumb = obj.optString("thumbnail", "").takeIf {
                        it.startsWith("https://") && it.length <= 512
                    }
                    Play(videoId = id, positionMs = pos, title = title, channel = channel, thumbnail = thumb)
                }
                "play_pause" -> PlayPause
                "set_playing" -> SetPlaying(obj.optBoolean("playing", true))
                "seek" -> {
                    val pos = obj.optLong("positionMs", -1L)
                    if (pos < 0L) null else Seek(pos)
                }
                "seek_delta" -> {
                    val delta = obj.optLong("deltaMs", 0L).coerceIn(-600_000L, 600_000L)
                    if (delta == 0L) null else SeekDelta(delta)
                }
                "volume_delta" -> {
                    val delta = obj.optInt("delta", 0).coerceIn(-1, 1)
                    if (delta == 0) null else VolumeDelta(delta)
                }
                "volume_set" -> {
                    val level = obj.optInt("level", -1)
                    if (level < 0 || level > 100) null else VolumeSet(level)
                }
                "search" -> {
                    val q = CastProtocol.sanitizeQuery(obj.optString("query")) ?: return null
                    Search(q)
                }
                else -> null
            }
        }
    }
}

data class CastHttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: String,
) {
    fun bearerToken(): String? {
        val raw = headers["authorization"] ?: return null
        if (!raw.startsWith("Bearer ", ignoreCase = true)) return null
        return raw.substring(7).trim().takeIf { it.isNotEmpty() }
    }
}

data class CastHttpResponse(
    val statusCode: Int,
    val headers: Map<String, String>,
    val body: String,
)

/**
 * Tiny bounded HTTP/1.1 parser & serializer for the TV's LAN control socket.
 * Used by both TvCastHost (server) and TvCastClient (LAN-only client) so LAN traffic never hits
 * Android's cleartext NetworkSecurityPolicy block while keeping public HTTPS strict.
 */
object CastHttpCodec {
    fun writeRequest(
        output: OutputStream,
        method: String,
        path: String,
        hostHeader: String,
        bearerToken: String?,
        bodyBytes: ByteArray = ByteArray(0),
    ) {
        val header = buildString {
            append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(hostHeader).append("\r\n")
            if (bearerToken != null) {
                append("Authorization: Bearer ").append(bearerToken).append("\r\n")
            }
            if (bodyBytes.isNotEmpty() || method == "POST") {
                append("Content-Type: application/json; charset=utf-8\r\n")
                append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            }
            append("Connection: close\r\n")
            append("\r\n")
        }.toByteArray(Charsets.US_ASCII)
        output.write(header)
        if (bodyBytes.isNotEmpty()) output.write(bodyBytes)
        output.flush()
    }

    fun readRequest(input: InputStream): CastHttpRequest? {
        val requestLine = readLineBounded(input, CastProtocol.MAX_HEADER_LINE_BYTES) ?: return null
        if (requestLine.isBlank()) return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase(Locale.US)
        val path = parts[1].substringBefore('?')

        val headers = readHeaders(input) ?: return null
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength < 0 || contentLength > CastProtocol.MAX_REQUEST_BYTES) return null

        val body = if (contentLength > 0) {
            val bytes = readExact(input, contentLength) ?: return null
            String(bytes, Charsets.UTF_8)
        } else {
            ""
        }

        return CastHttpRequest(method = method, path = path, headers = headers, body = body)
    }

    fun readResponse(input: InputStream): CastHttpResponse? {
        val statusLine = readLineBounded(input, CastProtocol.MAX_HEADER_LINE_BYTES) ?: return null
        if (!statusLine.startsWith("HTTP/", ignoreCase = true)) return null
        val parts = statusLine.split(' ')
        if (parts.size < 2) return null
        val statusCode = parts[1].toIntOrNull() ?: return null

        val headers = readHeaders(input) ?: return null
        val declaredLen = headers["content-length"]?.toIntOrNull()
        val bodyBytes = when {
            declaredLen != null -> {
                if (declaredLen < 0 || declaredLen > CastProtocol.MAX_REQUEST_BYTES) return null
                if (declaredLen == 0) ByteArray(0) else readExact(input, declaredLen) ?: return null
            }
            else -> readBoundedToEof(input, CastProtocol.MAX_REQUEST_BYTES) ?: return null
        }

        return CastHttpResponse(
            statusCode = statusCode,
            headers = headers,
            body = String(bodyBytes, Charsets.UTF_8),
        )
    }

    fun writeJsonResponse(output: OutputStream, statusCode: Int, reason: String, json: JSONObject) {
        val bodyBytes = json.toString().toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n")
            append("Cache-Control: no-store\r\n")
            append("\r\n")
        }.toByteArray(Charsets.US_ASCII)
        output.write(header)
        output.write(bodyBytes)
        output.flush()
    }

    private fun readHeaders(input: InputStream): Map<String, String>? {
        val headers = LinkedHashMap<String, String>()
        var count = 0
        while (count < CastProtocol.MAX_HEADERS) {
            val line = readLineBounded(input, CastProtocol.MAX_HEADER_LINE_BYTES) ?: return null
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim().lowercase(Locale.US)
                val value = line.substring(colon + 1).trim()
                headers[key] = value
            }
            count++
        }
        return headers
    }

    private fun readExact(input: InputStream, length: Int): ByteArray? {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(buf, offset, length - offset)
            if (n < 0) return null
            offset += n
        }
        return buf
    }

    private fun readBoundedToEof(input: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream(512)
        val chunk = ByteArray(2048)
        while (true) {
            val n = input.read(chunk)
            if (n < 0) break
            if (out.size() + n > maxBytes) return null
            out.write(chunk, 0, n)
        }
        return out.toByteArray()
    }

    private fun readLineBounded(input: InputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream(128)
        var prev = -1
        while (out.size() <= maxBytes) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else out.toString(Charsets.UTF_8.name())
            if (b == '\n'.code) {
                val bytes = out.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.UTF_8)
            }
            out.write(b)
            prev = b
        }
        return null
    }
}

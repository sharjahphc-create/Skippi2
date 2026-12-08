package com.decio.skipii

import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.net.InetAddress
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.ArrayDeque
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted Phone-to-TV sign-in transfer payload sent to `POST /signin/push`.
 * All fields are Base64-encoded (X.509 P-256 public key, 12-byte GCM IV, AES-256-GCM ciphertext+tag).
 */
data class EncryptedSignInPayload(
    val phonePublicKey: String,
    val iv: String,
    val ciphertext: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("phonePublicKey", phonePublicKey)
        .put("iv", iv)
        .put("ciphertext", ciphertext)

    companion object {
        fun parse(json: JSONObject?): EncryptedSignInPayload? {
            if (json == null) return null
            val pub = json.optString("phonePublicKey", "").trim()
            val iv = json.optString("iv", "").trim()
            val ct = json.optString("ciphertext", "").trim()
            if (pub.isEmpty() || iv.isEmpty() || ct.isEmpty()) return null
            return EncryptedSignInPayload(pub, iv, ct)
        }
    }
}

/**
 * Ephemeral ECDH (P-256) + HKDF-SHA256 + AES-256-GCM cryptography for Phone-to-TV sign-in.
 * Kept pure-JVM (no Android framework dependencies) so unit tests exercise the exact production code.
 * Never logs keys, shared secrets, IVs, or decrypted session payloads.
 */
object TvSignInCrypto {
    private const val EC_CURVE = "secp256r1"
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private val HKDF_SALT = "skipii-tv-signin-salt-v1".toByteArray(Charsets.UTF_8)
    private val HKDF_INFO = "skipii-tv-signin-aes256gcm-v1".toByteArray(Charsets.UTF_8)
    private val secureRandom = SecureRandom()

    fun generateKeyPair(): KeyPair {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec(EC_CURVE), secureRandom)
        return gen.generateKeyPair()
    }

    fun encodePublicKey(publicKey: PublicKey): String =
        publicKey.encoded.toByteString().base64()

    fun decodePublicKey(encodedBase64: String): PublicKey {
        val bytes = encodedBase64.decodeBase64()?.toByteArray()
            ?: throw IllegalArgumentException("Invalid Base64 public key")
        return KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))
    }

    /**
     * A short, URL-safe fingerprint (first 12 bytes of SHA-256, 16 characters) of a Base64 X.509 public key.
     * The TV puts it in the QR code, so the phone can check that the key it later fetches over the network
     * is the one the TV is showing, which defeats a fake TV or a man-in-the-middle on the Wi-Fi.
     */
    fun publicKeyFingerprint(publicKeyBase64: String): String? {
        val bytes = publicKeyBase64.decodeBase64()?.toByteArray() ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(digest.copyOf(12))
    }

    fun fingerprintMatches(expected: String, actual: String?): Boolean =
        actual != null && MessageDigest.isEqual(expected.toByteArray(Charsets.US_ASCII), actual.toByteArray(Charsets.US_ASCII))

    /** Phone side: generates an ephemeral P-256 keypair, derives AES-256-GCM via ECDH+HKDF, encrypts [plaintext]. */
    fun encryptForTv(tvPublicKeyBase64: String, plaintext: String): EncryptedSignInPayload {
        val tvPublicKey = decodePublicKey(tvPublicKeyBase64)
        val phoneKeyPair = generateKeyPair()
        val aesKey = deriveAes256Key(phoneKeyPair.private, tvPublicKey)
        try {
            val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            return EncryptedSignInPayload(
                phonePublicKey = encodePublicKey(phoneKeyPair.public),
                iv = iv.toByteString().base64(),
                ciphertext = ciphertext.toByteString().base64(),
            )
        } finally {
            aesKey.fill(0)
        }
    }

    /** TV side: derives AES-256-GCM from the TV's ephemeral private key and phone's public key, decrypts UTF-8 JSON. */
    fun decryptFromPhone(tvPrivateKey: PrivateKey, payload: EncryptedSignInPayload): String {
        val phonePublicKey = decodePublicKey(payload.phonePublicKey)
        val iv = payload.iv.decodeBase64()?.toByteArray()
            ?: throw IllegalArgumentException("Invalid IV encoding")
        if (iv.size != GCM_IV_BYTES) throw IllegalArgumentException("Invalid IV length")
        val ciphertext = payload.ciphertext.decodeBase64()?.toByteArray()
            ?: throw IllegalArgumentException("Invalid ciphertext encoding")
        if (ciphertext.size < 16) throw IllegalArgumentException("Invalid ciphertext length")
        val aesKey = deriveAes256Key(tvPrivateKey, phonePublicKey)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            val plainBytes = cipher.doFinal(ciphertext)
            return plainBytes.toString(Charsets.UTF_8)
        } finally {
            aesKey.fill(0)
        }
    }

    /** RFC 5869 HKDF-SHA256 (single 32-byte block) over the raw ECDH P-256 shared secret. */
    private fun deriveAes256Key(privateKey: PrivateKey, peerPublicKey: PublicKey): ByteArray {
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(privateKey)
        agreement.doPhase(peerPublicKey, true)
        val sharedSecret = agreement.generateSecret()
        var prk: ByteArray? = null
        return try {
            prk = hmacSha256(HKDF_SALT, sharedSecret)
            val expandInput = ByteArray(HKDF_INFO.size + 1)
            System.arraycopy(HKDF_INFO, 0, expandInput, 0, HKDF_INFO.size)
            expandInput[HKDF_INFO.size] = 0x01
            hmacSha256(prk, expandInput)
        } finally {
            sharedSecret.fill(0)
            prk?.fill(0)
        }
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }
}

data class SignInStartSession(
    val tvPublicKey: String,
    val expiresInMs: Long,
)

sealed interface SignInDecryptResult {
    data class Success(val plaintext: String) : SignInDecryptResult
    data object NoSession : SignInDecryptResult
    data object Expired : SignInDecryptResult
    data object AlreadyUsed : SignInDecryptResult
    data object WrongClient : SignInDecryptResult

    /** The TV's "Sign in with your phone" screen isn't open, so nobody asked for a sign-in. */
    data object NotOpen : SignInDecryptResult
    data class RateLimited(val retryAfterMs: Long) : SignInDecryptResult
    data object DecryptFailed : SignInDecryptResult
}

/**
 * In-memory ephemeral P-256 key store for TV phone sign-in:
 * - Only works while the TV user has the sign-in screen open ([openWindow] .. [closeWindow]); a phone that was
 *   merely paired for remote control can't sign the TV into an account on its own.
 * - The key pair is made when the screen opens, so its fingerprint can be shown in the QR code.
 * - Single-use: key pair is immediately cleared upon any decryption attempt.
 * - 2-minute expiry ([KEY_TTL_MS]).
 * - Bound to the paired `clientId` that called `/signin/start`.
 * - Rate-limited on `/signin/push` ([MAX_PUSH_ATTEMPTS_PER_WINDOW] per [RATE_WINDOW_MS]).
 */
class TvSignInKeyStore(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val KEY_TTL_MS = 120_000L
        const val RATE_WINDOW_MS = 60_000L
        const val MAX_PUSH_ATTEMPTS_PER_WINDOW = 5
    }

    private class EphemeralSession(
        var keyPair: KeyPair?,
        var clientId: String?,
        val expiresAtMs: Long,
        var consumed: Boolean = false,
    )

    private val lock = Any()
    private var windowOpen = false
    private var activeSession: EphemeralSession? = null
    private val pushTimestamps = ArrayDeque<Long>()

    val isWindowOpen: Boolean get() = synchronized(lock) { windowOpen }

    /**
     * The TV user opened "Sign in with your phone" (or asked for a new code): makes a fresh key pair, drops any
     * earlier one, and returns the key's fingerprint for the QR code.
     */
    fun openWindow(): String = synchronized(lock) {
        activeSession?.keyPair = null
        val kp = TvSignInCrypto.generateKeyPair()
        windowOpen = true
        activeSession = EphemeralSession(keyPair = kp, clientId = null, expiresAtMs = clock() + KEY_TTL_MS)
        TvSignInCrypto.publicKeyFingerprint(TvSignInCrypto.encodePublicKey(kp.public)).orEmpty()
    }

    /** The sign-in screen closed (cancelled, finished, or the listener stopped): nothing is accepted any more. */
    fun closeWindow() = synchronized(lock) {
        windowOpen = false
        activeSession?.keyPair = null
        activeSession = null
    }

    /**
     * Hands a paired phone the TV's public key for the screen that is open now and binds the sign-in to that phone.
     * Null when the screen isn't open, or its key already expired or was used.
     */
    fun startSession(clientId: String): SignInStartSession? = synchronized(lock) {
        if (!windowOpen) return@synchronized null
        val session = activeSession ?: return@synchronized null
        val kp = session.keyPair ?: return@synchronized null
        val now = clock()
        if (session.consumed || now >= session.expiresAtMs) return@synchronized null
        session.clientId = clientId
        SignInStartSession(
            tvPublicKey = TvSignInCrypto.encodePublicKey(kp.public),
            expiresInMs = (session.expiresAtMs - now).coerceAtLeast(1L),
        )
    }

    /**
     * Enforces rate limit, expiry, client binding, and single-use semantics, then decrypts [payload]
     * and destroys the ephemeral key pair.
     */
    fun consumeAndDecrypt(clientId: String, payload: EncryptedSignInPayload): SignInDecryptResult {
        val privateKey: PrivateKey = synchronized(lock) {
            if (!windowOpen) return SignInDecryptResult.NotOpen
            val now = clock()
            while (pushTimestamps.isNotEmpty() && now - pushTimestamps.first() >= RATE_WINDOW_MS) {
                pushTimestamps.removeFirst()
            }
            if (pushTimestamps.size >= MAX_PUSH_ATTEMPTS_PER_WINDOW) {
                val retryAfter = (RATE_WINDOW_MS - (now - pushTimestamps.first())).coerceAtLeast(1_000L)
                return SignInDecryptResult.RateLimited(retryAfter)
            }
            pushTimestamps.addLast(now)

            val session = activeSession ?: return SignInDecryptResult.NoSession
            if (session.consumed) return SignInDecryptResult.AlreadyUsed
            if (now >= session.expiresAtMs) {
                session.keyPair = null
                session.consumed = true
                return SignInDecryptResult.Expired
            }
            val boundClient = session.clientId ?: return SignInDecryptResult.NoSession // /signin/start not called yet
            if (boundClient != clientId) return SignInDecryptResult.WrongClient

            val key = session.keyPair?.private ?: run {
                session.consumed = true
                return SignInDecryptResult.AlreadyUsed
            }
            // Destroy immediately before decrypting so the ephemeral key can never be reused.
            session.keyPair = null
            session.consumed = true
            key
        }

        return try {
            val plaintext = TvSignInCrypto.decryptFromPhone(privateKey, payload)
            SignInDecryptResult.Success(plaintext)
        } catch (_: Exception) {
            SignInDecryptResult.DecryptFailed
        }
    }

    /** Same as [closeWindow]; kept so older call sites keep their meaning. */
    fun destroy() = closeWindow()
}

data class TvSignInHttpResponse(
    val statusCode: Int,
    val statusText: String,
    val body: JSONObject,
)

/**
 * Pure-JVM HTTP handler for `POST /signin/start` and `POST /signin/push` so TvCastHost
 * and unit tests share the exact authentication, expiry, single-use, and rate-limit rules.
 */
object TvSignInRouter {
    fun handleStart(
        request: CastHttpRequest,
        pairing: CastPairingManager,
        keyStore: TvSignInKeyStore,
    ): TvSignInHttpResponse {
        val sender = pairing.verifyBearer(request.bearerToken())
            ?: return TvSignInHttpResponse(401, "Unauthorized", JSONObject().put("error", "unauthorized"))
        val session = keyStore.startSession(sender.clientId)
            ?: return if (!keyStore.isWindowOpen) {
                TvSignInHttpResponse(403, "Forbidden", JSONObject().put("error", "signin_not_open"))
            } else {
                TvSignInHttpResponse(410, "Gone", JSONObject().put("error", "expired"))
            }
        return TvSignInHttpResponse(
            200,
            "OK",
            JSONObject()
                .put("tvPublicKey", session.tvPublicKey)
                .put("expiresInMs", session.expiresInMs),
        )
    }

    fun handlePush(
        request: CastHttpRequest,
        pairing: CastPairingManager,
        keyStore: TvSignInKeyStore,
        onImportSession: (String) -> Result<String>,
    ): TvSignInHttpResponse {
        val sender = pairing.verifyBearer(request.bearerToken())
            ?: return TvSignInHttpResponse(401, "Unauthorized", JSONObject().put("error", "unauthorized"))
        val json = runCatching { JSONObject(request.body) }.getOrNull()
        val payload = EncryptedSignInPayload.parse(json)
            ?: return TvSignInHttpResponse(400, "Bad Request", JSONObject().put("error", "invalid_payload"))

        return when (val decrypted = keyStore.consumeAndDecrypt(sender.clientId, payload)) {
            is SignInDecryptResult.RateLimited -> TvSignInHttpResponse(
                429,
                "Too Many Requests",
                JSONObject().put("error", "rate_limited").put("retryAfterMs", decrypted.retryAfterMs),
            )
            SignInDecryptResult.Expired -> TvSignInHttpResponse(
                410,
                "Gone",
                JSONObject().put("error", "expired"),
            )
            SignInDecryptResult.AlreadyUsed -> TvSignInHttpResponse(
                410,
                "Gone",
                JSONObject().put("error", "key_already_used"),
            )
            SignInDecryptResult.NoSession -> TvSignInHttpResponse(
                410,
                "Gone",
                JSONObject().put("error", "no_session"),
            )
            SignInDecryptResult.NotOpen -> TvSignInHttpResponse(
                403,
                "Forbidden",
                JSONObject().put("error", "signin_not_open"),
            )
            SignInDecryptResult.WrongClient -> TvSignInHttpResponse(
                403,
                "Forbidden",
                JSONObject().put("error", "wrong_client"),
            )
            SignInDecryptResult.DecryptFailed -> TvSignInHttpResponse(
                400,
                "Bad Request",
                JSONObject().put("error", "decrypt_failed"),
            )
            is SignInDecryptResult.Success -> {
                val imported = onImportSession(decrypted.plaintext)
                if (imported.isSuccess) {
                    TvSignInHttpResponse(
                        200,
                        "OK",
                        JSONObject().put("ok", true).put("name", imported.getOrDefault("")),
                    )
                } else {
                    TvSignInHttpResponse(
                        400,
                        "Bad Request",
                        JSONObject().put("error", "import_failed"),
                    )
                }
            }
        }
    }
}

/**
 * QR payload shown on the TV sign-in dialog (v2):
 * `{"v":2,"host":"192.168.1.42","port":48231,"tvId":"...","code":"1234","kf":"<16-char key fingerprint>","n":"Living Room"}`
 *
 * `kf` is the fingerprint of the TV's one-time public key. The phone refuses to send anything if the key it
 * gets from the TV doesn't match, so a fake TV or a man-in-the-middle can't pick up the session.
 */
data class TvSignInQrPayload(
    val v: Int = VERSION,
    val host: String,
    val port: Int,
    val tvId: String,
    val code: String,
    val keyFingerprint: String,
    val tvName: String = "",
) {
    fun toJsonString(): String = JSONObject()
        .put("v", v)
        .put("host", host)
        .put("port", port)
        .put("tvId", tvId)
        .put("code", code)
        .put("kf", keyFingerprint)
        .apply { if (tvName.isNotBlank()) put("n", tvName) }
        .toString()

    companion object {
        const val VERSION = 2
        const val MAX_NAME_CHARS = 24
        private val IPV4_LITERAL = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        private val IPV6_LITERAL = Regex("^[0-9a-fA-F:]+$")
        private val FINGERPRINT = Regex("^[A-Za-z0-9_-]{16}$")

        fun parse(raw: String?): TvSignInQrPayload? {
            if (raw.isNullOrBlank() || raw.length > 600) return null
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            if (obj.optInt("v", -1) != VERSION) return null
            val host = obj.optString("host", "").trim()
            val port = obj.optInt("port", -1)
            val tvId = obj.optString("tvId", "").trim()
            val code = obj.optString("code", "").trim()
            val fingerprint = obj.optString("kf", "").trim()
            if (host.isEmpty() || port !in 1024..65535 || tvId.isEmpty()) return null
            if (code.length != 4 || !code.all { it.isDigit() }) return null
            if (!FINGERPRINT.matches(fingerprint)) return null
            // Reject hostnames so scanning an untrusted QR never performs DNS resolution or leaves the LAN.
            if (!isNumericIpLiteral(host)) return null
            val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return null
            // A QR can never aim the session at this phone itself (loopback) or at an unassigned/link-local address.
            if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress || addr.isMulticastAddress) return null
            if (!CastLanGuard.isLanAddress(addr)) return null
            val name = CastProtocol.sanitizeName(obj.optString("n", ""), "").take(MAX_NAME_CHARS)
            return TvSignInQrPayload(
                host = host,
                port = port,
                tvId = tvId,
                code = code,
                keyFingerprint = fingerprint,
                tvName = name,
            )
        }

        private fun isNumericIpLiteral(host: String): Boolean =
            IPV4_LITERAL.matches(host) || (host.contains(':') && IPV6_LITERAL.matches(host))
    }
}

package com.decio.skipii

import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.net.InetAddress
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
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
    data class RateLimited(val retryAfterMs: Long) : SignInDecryptResult
    data object DecryptFailed : SignInDecryptResult
}

/**
 * In-memory ephemeral P-256 key store for TV phone sign-in:
 * - Single-use: key pair is immediately cleared upon any decryption attempt.
 * - 2-minute expiry ([KEY_TTL_MS]).
 * - Bound to the paired `clientId` that initiated `/signin/start`.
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
        val clientId: String,
        val expiresAtMs: Long,
        var consumed: Boolean = false,
    )

    private val lock = Any()
    private var activeSession: EphemeralSession? = null
    private val pushTimestamps = ArrayDeque<Long>()

    /** Creates a fresh ephemeral P-256 key pair in memory, invalidating any prior key pair. */
    fun startSession(clientId: String): SignInStartSession = synchronized(lock) {
        activeSession?.keyPair = null
        val kp = TvSignInCrypto.generateKeyPair()
        val now = clock()
        activeSession = EphemeralSession(
            keyPair = kp,
            clientId = clientId,
            expiresAtMs = now + KEY_TTL_MS,
            consumed = false,
        )
        SignInStartSession(
            tvPublicKey = TvSignInCrypto.encodePublicKey(kp.public),
            expiresInMs = KEY_TTL_MS,
        )
    }

    /**
     * Enforces rate limit, expiry, client binding, and single-use semantics, then decrypts [payload]
     * and destroys the ephemeral key pair.
     */
    fun consumeAndDecrypt(clientId: String, payload: EncryptedSignInPayload): SignInDecryptResult {
        val privateKey: PrivateKey = synchronized(lock) {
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
            if (session.clientId != clientId) return SignInDecryptResult.WrongClient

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

    /** Destroys any active ephemeral key pair (called on dialog cancel or TvCastHost.stop). */
    fun destroy() = synchronized(lock) {
        activeSession?.keyPair = null
        activeSession = null
    }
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
 * Backup QR payload rendered on the TV sign-in dialog:
 * `{"v":1,"host":"192.168.1.42","port":48231,"tvId":"...","code":"1234"}`
 */
data class TvSignInQrPayload(
    val v: Int = 1,
    val host: String,
    val port: Int,
    val tvId: String,
    val code: String,
) {
    fun toJsonString(): String = JSONObject()
        .put("v", v)
        .put("host", host)
        .put("port", port)
        .put("tvId", tvId)
        .put("code", code)
        .toString()

    companion object {
        private val IPV4_LITERAL = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        private val IPV6_LITERAL = Regex("^[0-9a-fA-F:]+$")

        fun parse(raw: String?): TvSignInQrPayload? {
            if (raw.isNullOrBlank()) return null
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            if (obj.optInt("v", -1) != 1) return null
            val host = obj.optString("host", "").trim()
            val port = obj.optInt("port", -1)
            val tvId = obj.optString("tvId", "").trim()
            val code = obj.optString("code", "").trim()
            if (host.isEmpty() || port !in 1..65535 || tvId.isEmpty()) return null
            if (code.length != 4 || !code.all { it.isDigit() }) return null
            // Reject hostnames so scanning an untrusted QR never performs DNS resolution or leaves the LAN.
            if (!isNumericIpLiteral(host)) return null
            val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return null
            if (!CastLanGuard.isLanAddress(addr)) return null
            return TvSignInQrPayload(v = 1, host = host, port = port, tvId = tvId, code = code)
        }

        private fun isNumericIpLiteral(host: String): Boolean =
            IPV4_LITERAL.matches(host) || (host.contains(':') && IPV6_LITERAL.matches(host))
    }
}

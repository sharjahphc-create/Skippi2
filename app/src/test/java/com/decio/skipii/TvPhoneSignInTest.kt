package com.decio.skipii

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class TvPhoneSignInTest {

    private fun sampleSessionJson(): String = JSONObject()
        .put("cookieHeader", "SAPISID=abc123; LOGIN_INFO=xyz789; __Secure-3PAPISID=def456; PREF=tz=America.Los_Angeles")
        .put("clientVersion", "2.20260901.00.00")
        .put("visitorData", "Cgt2aXNpdG9yX3Rlc3Q")
        .put("pageId", "109876543210987654321")
        .put("authUser", 0)
        .put("name", "Alex Rivera")
        .put("handle", "@alexrivera")
        .put("avatar", "https://yt3.ggpht.com/test-avatar")
        .put("googleAccount", "alex@example.com")
        .toString()

    private fun pairPhone(pairing: CastPairingManager, clientId: String = "phone-1"): String {
        val challenge = pairing.startChallenge("Pixel", forceNew = true)
        assertNotNull(challenge)
        val result = pairing.confirmPairing(challenge!!.code, clientId, "Pixel")
        assertTrue(result is PairConfirmResult.Paired)
        return (result as PairConfirmResult.Paired).token
    }

    @Test
    fun ecdhHkdfAesGcm_roundTripAndTamperRejection() {
        val tvKeyPair = TvSignInCrypto.generateKeyPair()
        val tvPubB64 = TvSignInCrypto.encodePublicKey(tvKeyPair.public)
        val session = sampleSessionJson()

        val encrypted = TvSignInCrypto.encryptForTv(tvPubB64, session)
        val decrypted = TvSignInCrypto.decryptFromPhone(tvKeyPair.private, encrypted)
        assertEquals(session, decrypted)

        // Tampering with ciphertext must fail GCM authentication.
        val tampered = encrypted.copy(
            ciphertext = encrypted.ciphertext.dropLast(2) + if (encrypted.ciphertext.endsWith("AA")) "BB" else "AA",
        )
        val tamperResult = runCatching { TvSignInCrypto.decryptFromPhone(tvKeyPair.private, tampered) }
        assertTrue(tamperResult.isFailure)

        // Wrong TV private key must fail decryption.
        val otherTvKeyPair = TvSignInCrypto.generateKeyPair()
        val wrongKeyResult = runCatching { TvSignInCrypto.decryptFromPhone(otherTvKeyPair.private, encrypted) }
        assertTrue(wrongKeyResult.isFailure)
    }

    @Test
    fun expiredEphemeralKey_rejectedAfterTwoMinutes() {
        var now = 1_000_000L
        val pairing = CastPairingManager(clock = { now })
        val keyStore = TvSignInKeyStore(clock = { now })
        keyStore.openWindow() // the TV's sign-in screen is open
        val token = pairPhone(pairing)

        val startResp = TvSignInRouter.handleStart(
            CastHttpRequest("POST", "/signin/start", mapOf("authorization" to "Bearer $token"), "{}"),
            pairing,
            keyStore,
        )
        assertEquals(200, startResp.statusCode)
        val tvPubKey = startResp.body.getString("tvPublicKey")

        // Advance past the 2-minute (120s) expiry window.
        now += TvSignInKeyStore.KEY_TTL_MS + 1_000L

        val encrypted = TvSignInCrypto.encryptForTv(tvPubKey, sampleSessionJson())
        var imported = false
        val pushResp = TvSignInRouter.handlePush(
            CastHttpRequest("POST", "/signin/push", mapOf("authorization" to "Bearer $token"), encrypted.toJson().toString()),
            pairing,
            keyStore,
        ) {
            imported = true
            Result.success("Alex Rivera")
        }

        assertEquals(410, pushResp.statusCode)
        assertEquals("expired", pushResp.body.getString("error"))
        assertEquals(false, imported)
    }

    @Test
    fun reusedEphemeralKey_rejectedAsSingleUse() {
        val now = 2_000_000L
        val pairing = CastPairingManager(clock = { now })
        val keyStore = TvSignInKeyStore(clock = { now })
        keyStore.openWindow() // the TV's sign-in screen is open
        val token = pairPhone(pairing)

        val startResp = TvSignInRouter.handleStart(
            CastHttpRequest("POST", "/signin/start", mapOf("authorization" to "Bearer $token"), "{}"),
            pairing,
            keyStore,
        )
        assertEquals(200, startResp.statusCode)
        val tvPubKey = startResp.body.getString("tvPublicKey")

        val encrypted = TvSignInCrypto.encryptForTv(tvPubKey, sampleSessionJson())
        val req = CastHttpRequest("POST", "/signin/push", mapOf("authorization" to "Bearer $token"), encrypted.toJson().toString())

        // First push succeeds.
        var importedJson: String? = null
        val firstResp = TvSignInRouter.handlePush(req, pairing, keyStore) { plaintext ->
            importedJson = plaintext
            Result.success("Alex Rivera")
        }
        assertEquals(200, firstResp.statusCode)
        assertEquals(sampleSessionJson(), importedJson)
        assertEquals("Alex Rivera", firstResp.body.getString("name"))

        // Replaying the exact same encrypted payload (or a new payload against the same TV key) must fail.
        val secondEncrypted = TvSignInCrypto.encryptForTv(tvPubKey, sampleSessionJson())
        val secondResp = TvSignInRouter.handlePush(
            CastHttpRequest("POST", "/signin/push", mapOf("authorization" to "Bearer $token"), secondEncrypted.toJson().toString()),
            pairing,
            keyStore,
        ) { Result.success("Alex Rivera") }

        assertEquals(410, secondResp.statusCode)
        assertEquals("key_already_used", secondResp.body.getString("error"))
    }

    @Test
    fun wrongOrMissingBearerToken_rejectedWith401() {
        val now = 3_000_000L
        val pairing = CastPairingManager(clock = { now })
        val keyStore = TvSignInKeyStore(clock = { now })
        keyStore.openWindow() // the TV's sign-in screen is open
        val validToken = pairPhone(pairing)

        // Missing bearer on /signin/start -> 401
        val noAuthStart = TvSignInRouter.handleStart(
            CastHttpRequest("POST", "/signin/start", emptyMap(), "{}"),
            pairing,
            keyStore,
        )
        assertEquals(401, noAuthStart.statusCode)

        // Wrong bearer on /signin/start -> 401
        val badAuthStart = TvSignInRouter.handleStart(
            CastHttpRequest("POST", "/signin/start", mapOf("authorization" to "Bearer wrong-token-123"), "{}"),
            pairing,
            keyStore,
        )
        assertEquals(401, badAuthStart.statusCode)

        // Valid start, then wrong bearer on /signin/push -> 401 (and must NOT consume key!)
        val startResp = TvSignInRouter.handleStart(
            CastHttpRequest("POST", "/signin/start", mapOf("authorization" to "Bearer $validToken"), "{}"),
            pairing,
            keyStore,
        )
        assertEquals(200, startResp.statusCode)
        val tvPubKey = startResp.body.getString("tvPublicKey")
        val encrypted = TvSignInCrypto.encryptForTv(tvPubKey, sampleSessionJson())

        val badAuthPush = TvSignInRouter.handlePush(
            CastHttpRequest("POST", "/signin/push", mapOf("authorization" to "Bearer bogus"), encrypted.toJson().toString()),
            pairing,
            keyStore,
        ) { Result.success("ShouldNotRun") }
        assertEquals(401, badAuthPush.statusCode)

        // Valid bearer still succeeds afterward because the unauthorized push was rejected before consuming the key.
        val validPush = TvSignInRouter.handlePush(
            CastHttpRequest("POST", "/signin/push", mapOf("authorization" to "Bearer $validToken"), encrypted.toJson().toString()),
            pairing,
            keyStore,
        ) { Result.success("Alex Rivera") }
        assertEquals(200, validPush.statusCode)
    }

    @Test
    fun pushRateLimiting_returns429AfterLimit() {
        val now = 4_000_000L
        val pairing = CastPairingManager(clock = { now })
        val keyStore = TvSignInKeyStore(clock = { now })
        keyStore.openWindow() // the TV's sign-in screen is open
        val token = pairPhone(pairing)

        val dummyPayload = EncryptedSignInPayload("AAAA", "BBBB", "CCCC").toJson().toString()
        repeat(TvSignInKeyStore.MAX_PUSH_ATTEMPTS_PER_WINDOW) {
            val resp = TvSignInRouter.handlePush(
                CastHttpRequest("POST", "/signin/push", mapOf("authorization" to "Bearer $token"), dummyPayload),
                pairing,
                keyStore,
            ) { Result.success("Alex") }
            assertEquals(410, resp.statusCode) // no_session, counts toward rate limit
        }

        val limited = TvSignInRouter.handlePush(
            CastHttpRequest("POST", "/signin/push", mapOf("authorization" to "Bearer $token"), dummyPayload),
            pairing,
            keyStore,
        ) { Result.success("Alex") }
        assertEquals(429, limited.statusCode)
        assertEquals("rate_limited", limited.body.getString("error"))
    }

    private val fp = "AbCdEfGhIjKlMnOp" // 16 characters, like a real fingerprint

    private fun qrJson(host: String = "192.168.1.42", port: Int = 48123, v: Int = 2, code: String = "1234", kf: String? = fp, n: String? = null): String =
        JSONObject().put("v", v).put("host", host).put("port", port).put("tvId", "tv-1").put("code", code)
            .apply { if (kf != null) put("kf", kf); if (n != null) put("n", n) }.toString()

    @Test
    fun qrPayload_roundTripAndLanValidation() {
        val payload = TvSignInQrPayload(host = "192.168.1.42", port = 48123, tvId = "tv-abc-123", code = "0492", keyFingerprint = fp, tvName = "Living Room")
        assertEquals(payload, TvSignInQrPayload.parse(payload.toJsonString()))
        assertNotNull(TvSignInQrPayload.parse(qrJson()))

        assertNull("public IP", TvSignInQrPayload.parse(qrJson(host = "8.8.8.8")))
        assertNull("hostname (no DNS)", TvSignInQrPayload.parse(qrJson(host = "evil.example.com")))
        assertNull("old version", TvSignInQrPayload.parse(qrJson(v = 1)))
        assertNull("non-digit code", TvSignInQrPayload.parse(qrJson(code = "12ab")))
        assertNull("port below 1024", TvSignInQrPayload.parse(qrJson(port = 80)))
        assertNull("port too high", TvSignInQrPayload.parse(qrJson(port = 70_000)))
    }

    @Test
    fun qrPayload_neverPointsAtThePhoneItselfOrAnUnassignedAddress() {
        assertNull("loopback", TvSignInQrPayload.parse(qrJson(host = "127.0.0.1")))
        assertNull("loopback range", TvSignInQrPayload.parse(qrJson(host = "127.1.2.3")))
        assertNull("unspecified", TvSignInQrPayload.parse(qrJson(host = "0.0.0.0")))
        assertNull("link-local", TvSignInQrPayload.parse(qrJson(host = "169.254.1.5")))
        assertNull("IPv6 loopback", TvSignInQrPayload.parse(qrJson(host = "::1")))
        for (host in listOf("10.0.0.5", "172.16.4.9", "192.168.0.2")) assertNotNull(host, TvSignInQrPayload.parse(qrJson(host = host)))
    }

    @Test
    fun qrPayload_requiresAWellFormedKeyFingerprint() {
        assertNull("missing", TvSignInQrPayload.parse(qrJson(kf = null)))
        assertNull("too short", TvSignInQrPayload.parse(qrJson(kf = "abc")))
        assertNull("bad characters", TvSignInQrPayload.parse(qrJson(kf = "AbCdEfGh IjKlMnO")))
        assertNull("too long", TvSignInQrPayload.parse(qrJson(kf = fp + "A")))
    }

    @Test
    fun qrPayload_tvNameIsCleanedAndShortened() {
        val parsed = TvSignInQrPayload.parse(qrJson(n = "Den\u0007 TV " + "x".repeat(60)))
        assertNotNull(parsed)
        assertTrue(parsed!!.tvName.length <= TvSignInQrPayload.MAX_NAME_CHARS)
        assertTrue(parsed.tvName.startsWith("Den TV"))
        assertEquals("", TvSignInQrPayload.parse(qrJson())!!.tvName)
        assertNull(TvSignInQrPayload.parse("x".repeat(700)))
    }

    @Test
    fun largeEncryptedSessionPayload_fitsInHttpCodec() {
        val tvKeyPair = TvSignInCrypto.generateKeyPair()
        val bigCookie = "SAPISID=abc123; LOGIN_INFO=xyz789; BIG=" + "x".repeat(10_000)
        val bigSession = JSONObject().put("cookieHeader", bigCookie).put("name", "Alex").toString()
        val encrypted = TvSignInCrypto.encryptForTv(TvSignInCrypto.encodePublicKey(tvKeyPair.public), bigSession)
        val body = encrypted.toJson().toString()
        val rawHttp = "POST /signin/push HTTP/1.1\r\nAuthorization: Bearer testtoken\r\nContent-Length: ${body.toByteArray().size}\r\n\r\n$body"
        val parsedReq = CastHttpCodec.readRequest(ByteArrayInputStream(rawHttp.toByteArray()))
        assertNotNull(parsedReq)
        val parsedPayload = EncryptedSignInPayload.parse(JSONObject(parsedReq!!.body))
        assertNotNull(parsedPayload)
        assertEquals(bigSession, TvSignInCrypto.decryptFromPhone(tvKeyPair.private, parsedPayload!!))
    }

    // ---- the TV's sign-in screen decides whether a sign-in is allowed at all ----

    private fun auth(token: String) = mapOf("authorization" to "Bearer $token")

    @Test
    fun pairedPhone_cannotSignInTheTv_whenNoSignInScreenIsOpen() {
        val now = 5_000_000L
        val pairing = CastPairingManager(clock = { now })
        val keyStore = TvSignInKeyStore(clock = { now }) // the TV user never opened "Sign in with your phone"
        val token = pairPhone(pairing)

        val start = TvSignInRouter.handleStart(CastHttpRequest("POST", "/signin/start", auth(token), "{}"), pairing, keyStore)
        assertEquals(403, start.statusCode)
        assertEquals("signin_not_open", start.body.getString("error"))

        // Even with a public key obtained some other way, the push is refused and nothing is imported.
        val someTvKey = TvSignInCrypto.encodePublicKey(TvSignInCrypto.generateKeyPair().public)
        val encrypted = TvSignInCrypto.encryptForTv(someTvKey, sampleSessionJson())
        var imported = false
        val push = TvSignInRouter.handlePush(
            CastHttpRequest("POST", "/signin/push", auth(token), encrypted.toJson().toString()), pairing, keyStore,
        ) { imported = true; Result.success("Intruder") }
        assertEquals(403, push.statusCode)
        assertEquals("signin_not_open", push.body.getString("error"))
        assertEquals(false, imported)
    }

    @Test
    fun closingTheSignInScreen_stopsAnInProgressSignIn() {
        val now = 5_100_000L
        val pairing = CastPairingManager(clock = { now })
        val keyStore = TvSignInKeyStore(clock = { now })
        keyStore.openWindow()
        val token = pairPhone(pairing)
        val start = TvSignInRouter.handleStart(CastHttpRequest("POST", "/signin/start", auth(token), "{}"), pairing, keyStore)
        assertEquals(200, start.statusCode)
        val encrypted = TvSignInCrypto.encryptForTv(start.body.getString("tvPublicKey"), sampleSessionJson())

        keyStore.closeWindow() // the TV user pressed Back

        var imported = false
        val push = TvSignInRouter.handlePush(
            CastHttpRequest("POST", "/signin/push", auth(token), encrypted.toJson().toString()), pairing, keyStore,
        ) { imported = true; Result.success("x") }
        assertEquals(403, push.statusCode)
        assertEquals(false, imported)
    }

    @Test
    fun keyFingerprintInTheQrMatchesTheKeyTheTvHandsOut() {
        val now = 5_200_000L
        val pairing = CastPairingManager(clock = { now })
        val keyStore = TvSignInKeyStore(clock = { now })
        val shownOnTv = keyStore.openWindow()
        assertEquals(16, shownOnTv.length)
        val token = pairPhone(pairing)

        val start = TvSignInRouter.handleStart(CastHttpRequest("POST", "/signin/start", auth(token), "{}"), pairing, keyStore)
        val fromNetwork = start.body.getString("tvPublicKey")
        assertTrue(TvSignInCrypto.fingerprintMatches(shownOnTv, TvSignInCrypto.publicKeyFingerprint(fromNetwork)))

        // Asking again gives the same key (it was made when the screen opened, not per request).
        val again = TvSignInRouter.handleStart(CastHttpRequest("POST", "/signin/start", auth(token), "{}"), pairing, keyStore)
        assertEquals(fromNetwork, again.body.getString("tvPublicKey"))
    }

    @Test
    fun aFakeTvsKeyDoesNotMatchTheFingerprintOnTheRealTvsScreen() {
        val real = TvSignInCrypto.publicKeyFingerprint(TvSignInCrypto.encodePublicKey(TvSignInCrypto.generateKeyPair().public))!!
        val attacker = TvSignInCrypto.encodePublicKey(TvSignInCrypto.generateKeyPair().public)
        assertEquals(false, TvSignInCrypto.fingerprintMatches(real, TvSignInCrypto.publicKeyFingerprint(attacker)))
        assertEquals(false, TvSignInCrypto.fingerprintMatches(real, null))
        assertEquals(false, TvSignInCrypto.fingerprintMatches(real, TvSignInCrypto.publicKeyFingerprint("not base64!!")))
        assertEquals(true, TvSignInCrypto.fingerprintMatches(real, real))
    }

    @Test
    fun newCode_makesANewKey_andTheOldQrStopsWorking() {
        val now = 5_300_000L
        val pairing = CastPairingManager(clock = { now })
        val keyStore = TvSignInKeyStore(clock = { now })
        val fp1 = keyStore.openWindow()
        val token = pairPhone(pairing)
        val oldKey = TvSignInRouter.handleStart(CastHttpRequest("POST", "/signin/start", auth(token), "{}"), pairing, keyStore).body.getString("tvPublicKey")

        val fp2 = keyStore.openWindow() // "New code" pressed on the TV
        assertTrue(fp1 != fp2)
        val newKey = TvSignInRouter.handleStart(CastHttpRequest("POST", "/signin/start", auth(token), "{}"), pairing, keyStore).body.getString("tvPublicKey")
        assertTrue(oldKey != newKey)

        // A phone that still holds the old key can't get a session in.
        val toOld = TvSignInCrypto.encryptForTv(oldKey, sampleSessionJson())
        var imported = false
        val push = TvSignInRouter.handlePush(
            CastHttpRequest("POST", "/signin/push", auth(token), toOld.toJson().toString()), pairing, keyStore,
        ) { imported = true; Result.success("x") }
        assertEquals(400, push.statusCode)
        assertEquals(false, imported)
    }

    @Test
    fun startAfterTheKeyExpired_isGone_notForbidden() {
        var now = 5_400_000L
        val pairing = CastPairingManager(clock = { now })
        val keyStore = TvSignInKeyStore(clock = { now })
        keyStore.openWindow()
        val token = pairPhone(pairing)
        now += TvSignInKeyStore.KEY_TTL_MS + 1_000L
        val start = TvSignInRouter.handleStart(CastHttpRequest("POST", "/signin/start", auth(token), "{}"), pairing, keyStore)
        assertEquals(410, start.statusCode)
        assertEquals("expired", start.body.getString("error"))
    }

    @Test
    fun loopbackTcpEndToEnd_pairingSignInAndPlayCommand() {
        val pairing = CastPairingManager()
        val keyStore = TvSignInKeyStore()
        keyStore.openWindow() // the TV's sign-in screen is open
        val receivedCommands = mutableListOf<CastCommand>()
        var importedSession: String? = null

        val server = java.net.ServerSocket().apply {
            reuseAddress = true
            bind(java.net.InetSocketAddress("127.0.0.1", 0))
        }
        val port = server.localPort
        val serverThread = Thread {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                client.use { s ->
                    val req = CastHttpCodec.readRequest(java.io.BufferedInputStream(s.getInputStream())) ?: return@use
                    val out = s.getOutputStream()
                    when {
                        req.method == "POST" && req.path == "/pair/start" -> {
                            val ch = pairing.startChallenge("Samsung", forceNew = false)!!
                            CastHttpCodec.writeJsonResponse(out, 200, "OK", JSONObject().put("codeForTest", ch.code))
                        }
                        req.method == "POST" && req.path == "/pair/confirm" -> {
                            val b = JSONObject(req.body)
                            val res = pairing.confirmPairing(b.getString("code"), b.getString("clientId"), b.getString("deviceName"))
                            val paired = res as PairConfirmResult.Paired
                            CastHttpCodec.writeJsonResponse(out, 200, "OK", JSONObject().put("token", paired.token).put("tvId", "tv-1").put("tvName", "KD-49X7500F"))
                        }
                        req.method == "POST" && req.path == "/signin/start" -> {
                            val r = TvSignInRouter.handleStart(req, pairing, keyStore)
                            CastHttpCodec.writeJsonResponse(out, r.statusCode, r.statusText, r.body)
                        }
                        req.method == "POST" && req.path == "/signin/push" -> {
                            val r = TvSignInRouter.handlePush(req, pairing, keyStore) { plain ->
                                importedSession = plain
                                Result.success("Sharjah PHC")
                            }
                            CastHttpCodec.writeJsonResponse(out, r.statusCode, r.statusText, r.body)
                        }
                        req.method == "POST" && req.path == "/command" -> {
                            assertNotNull(pairing.verifyBearer(req.bearerToken()))
                            val cmd = CastCommand.parse(JSONObject(req.body))!!
                            receivedCommands.add(cmd)
                            CastHttpCodec.writeJsonResponse(out, 200, "OK", JSONObject().put("ok", true))
                        }
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        fun send(path: String, body: JSONObject, token: String? = null): CastHttpResponse {
            java.net.Socket().use { s ->
                s.soTimeout = 4_000
                s.connect(java.net.InetSocketAddress("127.0.0.1", port), 4_000)
                CastHttpCodec.writeRequest(
                    output = java.io.BufferedOutputStream(s.getOutputStream()),
                    method = "POST",
                    path = path,
                    hostHeader = "127.0.0.1:$port",
                    bearerToken = token,
                    bodyBytes = body.toString().toByteArray(Charsets.UTF_8),
                )
                return CastHttpCodec.readResponse(java.io.BufferedInputStream(s.getInputStream()))!!
            }
        }

        try {
            // 1. Pair via 4-digit code
            val startPair = send("/pair/start", JSONObject().put("deviceName", "Samsung"))
            assertEquals(200, startPair.statusCode)
            val code = JSONObject(startPair.body).getString("codeForTest")

            val confirmPair = send("/pair/confirm", JSONObject().put("code", code).put("clientId", "phone-1").put("deviceName", "Samsung"))
            assertEquals(200, confirmPair.statusCode)
            val token = JSONObject(confirmPair.body).getString("token")

            // 2. Phone-to-TV encrypted sign-in
            val signInStart = send("/signin/start", JSONObject(), token)
            assertEquals(200, signInStart.statusCode)
            val tvPubKey = JSONObject(signInStart.body).getString("tvPublicKey")

            val session = sampleSessionJson()
            val encrypted = TvSignInCrypto.encryptForTv(tvPubKey, session)
            val signInPush = send("/signin/push", encrypted.toJson(), token)
            assertEquals(200, signInPush.statusCode)
            assertEquals("Sharjah PHC", JSONObject(signInPush.body).getString("name"))
            assertEquals(session, importedSession)

            // 3. Play on TV command
            val playCmd = CastCommand.Play(videoId = "dQw4w9WgXcQ", positionMs = 42_000L, title = "Test Video")
            val cmdResp = send("/command", playCmd.toJson(), token)
            assertEquals(200, cmdResp.statusCode)
            assertEquals(1, receivedCommands.size)
            assertEquals(playCmd, receivedCommands.first())
        } finally {
            server.close()
            serverThread.join(1_000)
        }
    }
}

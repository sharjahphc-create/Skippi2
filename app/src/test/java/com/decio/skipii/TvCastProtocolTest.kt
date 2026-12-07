package com.decio.skipii

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress

class TvCastProtocolTest {

    @Test
    fun pairingSucceedsWithValidCodeAndAuthenticatesBearerToken() {
        var now = 1_000L
        val mgr = CastPairingManager(clock = { now })

        val challenge = mgr.startChallenge(requesterName = "Pixel 9")
        assertNotNull(challenge)
        assertEquals(4, challenge!!.code.length)
        assertTrue(challenge.code.all { it.isDigit() })
        assertEquals("Pixel 9", challenge.requesterName)

        // Unpaired bearer token must be rejected before pairing completes.
        assertNull(mgr.verifyBearer("0".repeat(64)))

        val result = mgr.confirmPairing(challenge.code, clientId = "phone-1", deviceName = "Pixel 9")
        assertTrue(result is PairConfirmResult.Paired)
        val paired = result as PairConfirmResult.Paired
        assertTrue(paired.token.length >= 64)

        // Challenge is one-time use: replaying the same code fails as expired/consumed.
        val replay = mgr.confirmPairing(challenge.code, clientId = "phone-2", deviceName = "Other")
        assertEquals(PairConfirmResult.Expired, replay)

        // Issued bearer token verifies cleanly; tampered token is rejected.
        val authed = mgr.verifyBearer(paired.token)
        assertNotNull(authed)
        assertEquals("phone-1", authed!!.clientId)
        assertNull(mgr.verifyBearer(paired.token.dropLast(1) + if (paired.token.endsWith("0")) "1" else "0"))
    }

    @Test
    fun pairingPersistsHashedTokensAndSupportsUnpair() {
        var now = 5_000L
        val mgr = CastPairingManager(clock = { now })
        val challenge = mgr.startChallenge("Phone A")!!
        val paired = mgr.confirmPairing(challenge.code, "id-a", "Phone A") as PairConfirmResult.Paired

        val exported = mgr.exportPersisted()
        // Raw bearer token must never appear in persisted storage (only its SHA-256 hash).
        assertFalse(exported.contains(paired.token))

        val restored = CastPairingManager(clock = { now })
        restored.loadPersisted(exported)
        assertEquals("Phone A", restored.verifyBearer(paired.token)?.name)

        assertTrue(restored.unpair("id-a"))
        assertNull(restored.verifyBearer(paired.token))
    }

    @Test
    fun pairingExpiresAfterTtl() {
        var now = 10_000L
        val mgr = CastPairingManager(clock = { now })
        val challenge = mgr.startChallenge("Phone")!!

        now += CastProtocol.PAIRING_CODE_TTL_MS + 1L
        assertNull(mgr.currentChallenge())
        assertEquals(PairConfirmResult.Expired, mgr.confirmPairing(challenge.code, "id-1", "Phone"))
    }

    @Test
    fun pairingLocksOutAfterRepeatedWrongCodes() {
        var now = 20_000L
        val mgr = CastPairingManager(clock = { now })
        val challenge = mgr.startChallenge("Phone")!!
        val wrong = if (challenge.code == "0000") "9999" else "0000"

        repeat(CastProtocol.MAX_PAIR_ATTEMPTS - 1) {
            assertEquals(PairConfirmResult.InvalidCode, mgr.confirmPairing(wrong, "id-1", "Phone"))
        }
        val locked = mgr.confirmPairing(wrong, "id-1", "Phone")
        assertTrue(locked is PairConfirmResult.LockedOut)
        assertNull(mgr.startChallenge("Phone"))

        // Even the formerly valid code cannot bypass an active lockout.
        assertTrue(mgr.confirmPairing(challenge.code, "id-1", "Phone") is PairConfirmResult.LockedOut)

        // After cooldown elapses, a fresh challenge can be started.
        now += CastProtocol.LOCKOUT_DURATION_MS + 1L
        val next = mgr.startChallenge("Phone")
        assertNotNull(next)
        assertNotEquals(0L, next!!.expiresAtMs)
    }

    @Test
    fun lanGuardAllowsPrivateAddressesAndRejectsPublicIps() {
        assertTrue(CastLanGuard.isLanAddress(InetAddress.getByName("192.168.1.42")))
        assertTrue(CastLanGuard.isLanAddress(InetAddress.getByName("10.0.0.15")))
        assertTrue(CastLanGuard.isLanAddress(InetAddress.getByName("172.16.5.9")))
        assertTrue(CastLanGuard.isLanAddress(InetAddress.getByName("169.254.10.20")))
        assertTrue(CastLanGuard.isLanAddress(InetAddress.getByName("127.0.0.1")))
        assertTrue(CastLanGuard.isLanAddress(InetAddress.getByName("fe80::1")))
        assertTrue(CastLanGuard.isLanAddress(InetAddress.getByName("fd12:3456:789a::1")))

        assertFalse(CastLanGuard.isLanAddress(InetAddress.getByName("8.8.8.8")))
        assertFalse(CastLanGuard.isLanAddress(InetAddress.getByName("1.1.1.1")))
        assertFalse(CastLanGuard.isLanAddress(InetAddress.getByName("172.32.0.1")))
        assertFalse(CastLanGuard.isLanAddress(InetAddress.getByName("2606:4700:4700::1111")))
    }

    @Test
    fun httpCodecParsesBoundedRequestsAndWritesJsonResponses() {
        val body = """{"type":"search","query":"lofi beats"}"""
        val raw = buildString {
            append("POST /command?ignored=1 HTTP/1.1\r\n")
            append("Host: 192.168.1.20:45123\r\n")
            append("Authorization: Bearer abcdef1234567890abcdef1234567890\r\n")
            append("Content-Length: ${body.toByteArray().size}\r\n")
            append("\r\n")
            append(body)
        }
        val req = CastHttpCodec.readRequest(ByteArrayInputStream(raw.toByteArray()))
        assertNotNull(req)
        assertEquals("POST", req!!.method)
        assertEquals("/command", req.path)
        assertEquals("abcdef1234567890abcdef1234567890", req.bearerToken())
        assertEquals(body, req.body)

        // Oversized Content-Length must be rejected immediately.
        val tooLarge = "POST /command HTTP/1.1\r\nContent-Length: ${CastProtocol.MAX_REQUEST_BYTES + 1}\r\n\r\n"
        assertNull(CastHttpCodec.readRequest(ByteArrayInputStream(tooLarge.toByteArray())))

        // Response serialization includes JSON content type and no-store header.
        val out = ByteArrayOutputStream()
        CastHttpCodec.writeJsonResponse(out, 200, "OK", JSONObject().put("ok", true))
        val text = out.toString(Charsets.UTF_8.name())
        assertTrue(text.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(text.contains("Cache-Control: no-store"))
        assertTrue(text.endsWith("""{"ok":true}"""))
    }

    @Test
    fun commandParsingValidatesVideoIdAndSearchQuery() {
        val play = CastCommand.parse(
            JSONObject()
                .put("type", "play")
                .put("videoId", "dQw4w9WgXcQ")
                .put("positionMs", 42_000L)
                .put("title", "Demo")
                .put("thumbnail", "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"),
        ) as? CastCommand.Play
        assertNotNull(play)
        assertEquals("dQw4w9WgXcQ", play!!.videoId)
        assertEquals(42_000L, play.positionMs)

        // Malformed video IDs and javascript: thumbnails must be rejected/stripped.
        assertNull(CastCommand.parse(JSONObject().put("type", "play").put("videoId", "../etc/passwd")))
        val unsafeThumb = CastCommand.parse(
            JSONObject()
                .put("type", "play")
                .put("videoId", "dQw4w9WgXcQ")
                .put("thumbnail", "javascript:alert(1)"),
        ) as CastCommand.Play
        assertNull(unsafeThumb.thumbnail)

        val search = CastCommand.parse(JSONObject().put("type", "search").put("query", "  android tv\n ")) as? CastCommand.Search
        assertEquals("android tv", search?.query)
        assertNull(CastCommand.parse(JSONObject().put("type", "search").put("query", "   ")))
    }
}

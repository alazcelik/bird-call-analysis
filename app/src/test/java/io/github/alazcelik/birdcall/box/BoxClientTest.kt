package io.github.alazcelik.birdcall.box

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class BoxClientTest {
    private val statusJson = JSONObject()
        .put("time", 1797453793.2).put("time_ok", true).put("uptime_s", 5321).put("recording", true).put("paused", false)
        .put("mic", JSONObject().put("ok", true).put("name", "DJI MIC MINI")).put("level_db", -48.5)
        .put("today", JSONObject().put("captures", 41).put("species", 12).put("threatened", 1).put("unknown", 3))
        .put("total_captures", 230).put("power_ok", true).put("power_warning", true)

    private fun event(id: Long) = JSONObject().put("id", id).put("kind", "species").put("scientific", "Parus major")
        .put("common", "Great Tit").put("group", "bird").put("iucn", "LC").put("first_ts", 1797450000.0 + id)
        .put("last_ts", 1797450010.0 + id).put("detections", 2).put("confidence", 0.8).put("clip", true).put("clip_s", 6.0)

    /** A box with code 1234 that answers hello and status; [extra] handles the rest. */
    private fun box(extra: FakeBox.(JSONObject, (JSONObject) -> Unit) -> Unit = { req, send -> send(FakeBox.err(req, "unknown_cmd")) }) =
        FakeBox { req, send ->
            when (req.getString("cmd")) {
                "hello" -> send(
                    if (req.optString("code") == "1234") FakeBox.ok(req)
                        .put("box", JSONObject().put("name", "BirdBox-Okul").put("id", "b8:27:eb:01").put("version", "1.0").put("protocol", 1))
                        .put("status", statusJson)
                    else FakeBox.err(req, "bad_code")
                )
                else -> extra(req, send)
            }
        }

    private suspend fun connect(b: FakeBox, timeoutMs: Long = 5_000) = BoxClient(TcpTransport.open("127.0.0.1", b.port), timeoutMs)

    @Test
    fun helloParsesBoxAndStatus() = runBlocking {
        box().use { b ->
            val c = connect(b)
            val h = c.hello("1234")
            assertEquals("BirdBox-Okul", h.box.name)
            assertEquals("b8:27:eb:01", h.box.id)
            assertEquals(41, h.status.today.captures)
            assertEquals("DJI MIC MINI", h.status.micName)
            assertTrue(h.status.powerWarning)
            val req = b.requests.first()
            assertEquals("hello", req.getString("cmd"))
            assertEquals(1, req.getInt("version"))
            c.close()
        }
    }

    @Test
    fun wrongCodeIsReported() = runBlocking {
        box().use { b ->
            val c = connect(b)
            try {
                c.hello("9999"); fail("expected bad_code")
            } catch (e: BoxException) {
                assertTrue(e.wrongCode)
                assertEquals(BoxException.BAD_CODE, e.code)
            }
            assertTrue("connection stays usable", c.isOpen)
            c.close()
        }
    }

    @Test
    fun repliesMatchedByIdWithInterleavedPushes() = runBlocking {
        val held = CountDownLatch(1)
        var heldSummary: JSONObject? = null
        box { req, send ->
            when (req.getString("cmd")) {
                "summary" -> heldSummary = req // answered later, after the status request
                "status" -> {
                    send(JSONObject().put("push", "event").put("event", event(77)))
                    send(JSONObject().put("push", "status").put("status", JSONObject(statusJson.toString()).put("level_db", -30.0)))
                    send(FakeBox.ok(req).put("status", statusJson))
                    send(FakeBox.ok(heldSummary!!).put("day", "2026-12-20").put("species", JSONArray()).put("unknown", 4))
                    held.countDown()
                }
            }
        }.use { b ->
            val c = connect(b)
            c.hello("1234")
            val pushedEvent = async { c.pushes.filterIsInstance<BoxPush.Event>().first() }
            val pushedStatus = async { c.pushes.filterIsInstance<BoxPush.Status>().first() }
            kotlinx.coroutines.delay(50) // let the collectors subscribe
            val summary = async { c.summary("2026-12-20") }
            // Make sure the summary request is out before status.
            withTimeout(2_000) { while (b.requests.none { it.optString("cmd") == "summary" }) kotlinx.coroutines.delay(5) }
            val status = c.status()
            assertEquals(-48.5f, status.levelDb)
            assertEquals(4, summary.await().unknown)
            assertEquals(77L, withTimeout(2_000) { pushedEvent.await() }.event.id)
            assertEquals(-30f, withTimeout(2_000) { pushedStatus.await() }.status.levelDb)
            assertTrue(held.await(1, TimeUnit.SECONDS))
            val ids = b.requests.map { it.getLong("id") }
            assertEquals("request ids are unique", ids.size, ids.toSet().size)
            c.close()
        }
    }

    @Test
    fun eventsArePagedUntilNoMore() = runBlocking {
        box { req, send ->
            if (req.getString("cmd") == "events") {
                val after = req.getLong("after_id")
                val limit = req.getInt("limit")
                val ids = ((after + 1)..450L).take(limit)
                send(FakeBox.ok(req).put("events", JSONArray(ids.map { event(it) })).put("more", ids.isNotEmpty() && ids.last() < 450))
            }
        }.use { b ->
            val c = connect(b)
            c.hello("1234")
            var pages = 0
            val all = c.allEventsAfter(0, pageSize = 200) { pages++ }
            assertEquals((1..450L).toList(), all.map { it.id })
            assertEquals(3, pages)
            assertEquals(listOf(0L, 200L, 400L), b.requests.filter { it.getString("cmd") == "events" }.map { it.getLong("after_id") })
            // Incremental: nothing new after the newest id.
            assertTrue(c.allEventsAfter(450).isEmpty())
            c.close()
        }
    }

    @Test
    fun clipIsDownloadedInChunks() = runBlocking {
        val clip = Random(7).nextBytes(120_000)
        box { req, send ->
            when (req.getString("cmd")) {
                "clip" -> {
                    assertEquals("capture id is sent as 'capture'", 12L, req.getLong("capture"))
                    val off = req.getInt("offset")
                    val n = minOf(req.getInt("size"), clip.size - off)
                    send(
                        FakeBox.ok(req).put("format", "webm-opus").put("total", clip.size).put("offset", off)
                            .put("data", Base64.getEncoder().encodeToString(clip.copyOfRange(off, off + n)))
                    )
                }
                "thumb" -> send(FakeBox.ok(req).put("format", "jpeg").put("image", Base64.getEncoder().encodeToString(byteArrayOf(-1, -40, -1, 1, 2))))
            }
        }.use { b ->
            val c = connect(b)
            c.hello("1234")
            val out = ByteArrayOutputStream()
            val progress = ArrayList<Pair<Long, Long>>()
            val total = c.clip(12, out, chunk = 49_152) { d, t -> progress += d to t }
            assertEquals(clip.size.toLong(), total)
            assertArrayEquals(clip, out.toByteArray())
            assertEquals(3, progress.size)
            assertEquals(clip.size.toLong() to clip.size.toLong(), progress.last())
            assertEquals(listOf(0, 49_152, 98_304), b.requests.filter { it.getString("cmd") == "clip" }.map { it.getInt("offset") })
            assertArrayEquals(byteArrayOf(-1, -40, -1, 1, 2), c.thumb(12))
            c.close()
        }
    }

    @Test
    fun timeoutDoesNotBreakTheConnection() = runBlocking {
        box { req, send ->
            if (req.getString("cmd") == "status" && req.getLong("id") == 2L) return@box // swallow the first status
            send(FakeBox.ok(req).put("status", statusJson))
        }.use { b ->
            val c = connect(b, timeoutMs = 300)
            c.hello("1234")
            try {
                c.status(); fail("expected timeout")
            } catch (e: BoxException) {
                assertEquals(BoxException.TIMEOUT, e.code)
            }
            assertEquals(5321L, c.status().uptimeS)
            c.close()
        }
    }

    @Test
    fun dropFailsPendingRequests() = runBlocking {
        box { _, _ -> hangUp() }.use { b ->
            val c = connect(b)
            c.hello("1234")
            try {
                c.status(); fail("expected disconnect")
            } catch (e: BoxException) {
                assertEquals(BoxException.DISCONNECTED, e.code)
            }
            assertNotNull(withTimeout(2_000) { c.closed.first { it != null } })
            assertFalse(c.isOpen)
            try {
                c.status(); fail("closed client must refuse")
            } catch (e: BoxException) {
                assertEquals(BoxException.DISCONNECTED, e.code)
            }
        }
    }

    @Test
    fun errorRepliesCarryTheBoxCode() = runBlocking {
        box { req, send -> send(FakeBox.err(req, "not_found")) }.use { b ->
            val c = connect(b)
            c.hello("1234")
            try {
                c.thumb(5); fail()
            } catch (e: BoxException) {
                assertEquals(BoxException.NOT_FOUND, e.code)
            }
            c.close()
        }
    }
}

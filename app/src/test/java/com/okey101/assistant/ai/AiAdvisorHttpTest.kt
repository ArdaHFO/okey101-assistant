package com.okey101.assistant.ai

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread

/**
 * Gerçek HTTP yolunu minik yerel bir sunucuyla test eder:
 * - Varsayılan Luna metin isteği ve önceki Terra istemcisinin uyumluluğu
 * - reasoning_effort 400 alırsa parametresiz tekrar denenmeli
 * - 401/404 gibi hatalar kullanıcıya anlaşılır iletilmeli
 * - strateji JSON'u doğru çözülmeli
 *
 * (com.sun.net.httpserver yerine java.net.ServerSocket: Android birim testi
 *  derleyicisinde jdk.httpserver modülü görünmüyor.)
 */
class AiAdvisorHttpTest {

    private lateinit var server: ServerSocket
    private var serverThread: Thread? = null
    private val requests = Collections.synchronizedList(ArrayList<String>())
    @Volatile
    private var responder: (String) -> Pair<Int, String> = { 200 to okResponse("OK") }

    private fun okResponse(content: String): String =
        """{"choices":[{"message":{"role":"assistant","content":${JSONObject.quote(content)}}}]}"""

    @Before
    fun setUp() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        serverThread = thread(isDaemon = true, name = "ai-test-server") {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                try {
                    socket.use { handle(it) }
                } catch (_: Exception) {
                }
            }
        }
    }

    @After
    fun tearDown() {
        runCatching { server.close() }
        serverThread?.join(800)
    }

    private fun handle(socket: java.net.Socket) {
        val input = socket.getInputStream()
        val body = readRequestBody(input)
        requests.add(body)
        val (code, response) = responder(body)
        val bytes = response.toByteArray(Charsets.UTF_8)
        val reason = if (code in 200..299) "OK" else "ERR"
        val header = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        val out = socket.getOutputStream()
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        out.write(bytes)
        out.flush()
    }

    private fun readRequestBody(input: InputStream): String {
        val header = ByteArrayOutputStream()
        val tail = ArrayDeque<Int>()
        while (true) {
            val b = input.read()
            if (b < 0) break
            header.write(b)
            tail.addLast(b)
            if (tail.size > 4) tail.removeFirst()
            if (tail.size == 4 && tail.toList() == listOf(13, 10, 13, 10)) break
        }
        val headerText = header.toString(Charsets.ISO_8859_1.name())
        val length = Regex("(?i)Content-Length:\\s*(\\d+)")
            .find(headerText)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) break
            read += n
        }
        return String(body, 0, read, Charsets.UTF_8)
    }

    private fun advisor(model: String = AiSettings.DEFAULT_MODEL): AiAdvisor =
        AiAdvisor(
            AiSettings(
                baseUrl = "http://127.0.0.1:${server.localPort}",
                apiKey = "test-key",
                model = model,
            )
        )

    @Test
    fun `varsayilan luna metin isteginde reasoning none kullanir`() = runBlocking {
        advisor().testConnection()
        val body = JSONObject(requests.single())
        assertEquals("gpt-6-luna", body.getString("model"))
        assertEquals("none", body.getString("reasoning_effort"))
    }

    @Test
    fun `terra isteginde token limiti yok reasoning var`() = runBlocking {
        responder = { 200 to okResponse("OK") }
        val result = advisor("gpt-6.1-terra").testConnection()
        assertTrue(result, result.contains("Bağlantı OK"))
        assertEquals(1, requests.size)
        val body = JSONObject(requests[0])
        assertEquals("gpt-6.1-terra", body.getString("model"))
        assertFalse("max_tokens gönderilmemeli", body.has("max_tokens"))
        assertFalse("max_completion_tokens gönderilmemeli", body.has("max_completion_tokens"))
        assertEquals("low", body.getString("reasoning_effort"))
    }

    @Test
    fun `reasoning 400 alirsa parametresiz tekrar dener`() = runBlocking {
        responder = { body ->
            if (body.contains("\"reasoning_effort\"")) {
                400 to """{"error":{"message":"Unsupported parameter: reasoning_effort"}}"""
            } else {
                200 to okResponse("OK")
            }
        }
        val result = advisor().testConnection()
        assertTrue(result, result.contains("Bağlantı OK"))
        assertEquals("iki istek beklenir", 2, requests.size)
        assertFalse(JSONObject(requests[1]).has("reasoning_effort"))
    }

    @Test
    fun `401 anlasilir hata verir`() {
        responder = { 401 to """{"error":{"message":"Invalid API key"}}""" }
        val e = runCatching { runBlocking { advisor().testConnection() } }.exceptionOrNull()
        assertTrue("AiException beklenir: $e", e is AiException)
        val msg = e?.message.orEmpty()
        assertTrue(msg, msg.contains("401"))
        assertTrue(msg, msg.contains("API anahtarı geçersiz"))
    }

    @Test
    fun `404 model hatasi acikca soylenir`() {
        responder = { 404 to """{"error":{"message":"The model gpt-9 does not exist"}}""" }
        val e = runCatching { runBlocking { advisor("gpt-9").testConnection() } }.exceptionOrNull()
        val msg = e?.message.orEmpty()
        assertTrue(msg, msg.contains("404"))
        assertTrue(msg, msg.contains("Model veya adres bulunamadı"))
    }

    @Test
    fun `strateji JSON'u cozulur`() = runBlocking {
        responder = {
            200 to okResponse("""{"action":"AT: Y13","reasoning":"Çöpteki M8 elini büyütmüyor.","confidence":0.87}""")
        }
        val ctx = StrategyContext(
            handTiles = listOf("K5", "Y13", "M8"),
            okeyTile = "K6",
            opened = false,
            discardTop = "M8",
            handSize = 22,
            isMyTurn = true,
            localMove = "AT: Y13",
            bestOpeningPoints = 89,
            canOpen = false,
            openingPlanText = null,
            bestSetsText = "K5-K6-K7",
            potential = 42,
            drawGain = 4,
            discardHistory = listOf("S3", "M8"),
        )
        val rec = advisor().getStrategicMove(ctx)
        assertEquals("AT: Y13", rec.action)
        assertEquals("Çöpteki M8 elini büyütmüyor.", rec.reasoning)
        assertEquals(0.87, rec.confidence.toDouble(), 0.0001)
        val body = requests[0]
        assertTrue(body.contains("SON ÇÖP GEÇMİŞİ"))
        assertTrue(body.contains("101"))
        assertTrue(body.contains("AT: Y13"))
    }

    @Test
    fun `bos icerik hata verir`() {
        responder = { 200 to """{"choices":[{"message":{"content":""}}]}""" }
        val e = runCatching { runBlocking { advisor().testConnection() } }.exceptionOrNull()
        assertTrue(e is AiException)
        assertTrue(e?.message.orEmpty().contains("boş içerik"))
    }
}

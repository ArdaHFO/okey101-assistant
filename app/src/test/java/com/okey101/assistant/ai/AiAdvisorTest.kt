package com.okey101.assistant.ai

import com.okey101.assistant.engine.RawTile
import com.okey101.assistant.engine.TileColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiAdvisorTest {

    private val advisor = AiAdvisor(AiSettings(apiKey = "test-key"))

    @Test
    fun `duz JSON tas listesini okur`() {
        val tiles = advisor.parseTiles("""[{"color":"K","number":5},{"color":"M","number":11}]""")
        assertNotNull(tiles)
        assertEquals(2, tiles!!.size)
        assertEquals(RawTile.Concrete(TileColor.RED, 5), tiles[0])
        assertEquals(RawTile.Concrete(TileColor.BLUE, 11), tiles[1])
    }

    @Test
    fun `markdown citindeki JSON'u okur`() {
        val text = "İşte:\n```json\n[{\"color\":\"S\",\"number\":13}]\n```"
        val tiles = advisor.parseTiles(text)
        assertEquals(listOf<RawTile>(RawTile.Concrete(TileColor.BLACK, 13)), tiles)
    }

    @Test
    fun `kisa gosterim joker ve sahte okey`() {
        val tiles = advisor.parseTiles("""["K5","M11",{"joker":true},{"false_okey":true}]""")
        assertNotNull(tiles)
        assertEquals(4, tiles!!.size)
        assertEquals(RawTile.Concrete(TileColor.RED, 5), tiles[0])
        assertEquals(RawTile.Concrete(TileColor.BLUE, 11), tiles[1])
        assertTrue(tiles[2] is RawTile.OkeyFace)
        assertTrue(tiles[3] is RawTile.FalseOkeyFace)
    }

    @Test
    fun `bozuk veya bos JSON null doner`() {
        assertNull(advisor.parseTiles("taş yok"))
        assertNull(advisor.parseTiles("[]"))
        assertNull(advisor.parseTiles("["))
    }

    @Test
    fun keepsUnreadableSlotsInTheirOriginalPositions() {
        assertEquals(
            listOf(RawTile.Concrete(TileColor.RED, 5), null, null, null, RawTile.Concrete(TileColor.BLUE, 8)),
            advisor.parseTiles("""["K5",null,{"color":"X","number":5},{"color":"M","number":8.5},"M8"]"""),
        )
        assertEquals(listOf(null), advisor.parseTiles("""[{"joker":true,"false_okey":true}]"""))
    }

    @Test
    fun `dengeli JSON nesnesi ayiklanir`() {
        val text = "cevap: {\"action\":\"AT: K5\",\"reasoning\":\"çöp {garip} \\\"alıntı\\\"\",\"confidence\":0.8} teşekkürler"
        val obj = advisor.extractJsonObject(text)
        assertNotNull(obj)
        assertEquals("AT: K5", obj!!.getString("action"))
        assertEquals(0.8, obj.getDouble("confidence"), 0.0001)
    }

    @Test
    fun `ic ice parantezli JSON ayiklanir`() {
        val text = """{"action":"AT: M8","meta":{"a":1},"confidence":0.5}"""
        val obj = advisor.extractJsonObject(text)
        assertNotNull(obj)
        assertEquals("AT: M8", obj!!.getString("action"))
    }

    @Test
    fun `api hata mesaji ayiklanir`() {
        assertEquals(
            "Invalid model",
            extractApiErrorMessage("""{"error":{"message":"Invalid model"}}"""),
        )
        assertEquals("rate limit", extractApiErrorMessage("""{"message":"rate limit"}"""))
        assertNull(extractApiErrorMessage("düz metin"))
    }

    @Test
    fun `onceki openai varsayilani luna olur ve acik secimler korunur`() {
        val previous = "gpt-6.1-terra"
        val current = "gpt-6-luna"
        assertEquals(current, AiSettings().model)
        assertEquals(current, AiSettings.resolveSavedModel(AiSettings.DEFAULT_BASE, null, false))
        assertEquals(current, AiSettings.resolveSavedModel("api.openai.com/v1/chat/completions/", previous, false))
        assertEquals(previous, AiSettings.resolveSavedModel(AiSettings.DEFAULT_BASE, previous, true))
        assertEquals(previous, AiSettings.resolveSavedModel("https://gateway.example/v1", previous, false))
        assertEquals("custom-model", AiSettings.resolveSavedModel(AiSettings.DEFAULT_BASE, "custom-model", false))
    }
}

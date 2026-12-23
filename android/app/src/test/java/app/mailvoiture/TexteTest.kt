package app.mailvoiture

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
class TexteTest {
    private fun b64(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
    private fun partie(type: String, t: String) = JSONObject().put("mimeType", type).put("body", JSONObject().put("data", b64(t)))
    private fun brut(de: String, objet: String, p: JSONObject) = JSONObject().put("id", "x").put("payload", p.put("headers",
        JSONArray().put(JSONObject().put("name", "From").put("value", de)).put(JSONObject().put("name", "Subject").put("value", objet))))

    /** version-web.json est produit par le code de index.html. */
    @Test fun memeResultatQueLaVersionWeb() {
        val a = JSONArray(javaClass.getResource("/version-web.json")!!.readText())
        for (k in 0 until a.length()) a.getJSONObject(k).let {
            assertEquals(it.getString("v"), Texte.normalise(Texte.nettoie(it.getString("t")), it.getBoolean("a")))
        }
    }

    @Test fun mailHtml() {
        val m = Texte.lisMail(brut("\"Léa Roy\" <lea@x.fr>", "Dîner", JSONObject().put("mimeType", "multipart/alternative").put("parts",
            JSONArray().put(partie("text/html", "<style>p{}</style><p>Été &amp; soleil</p><p>À 20h</p>")))))
        assertEquals("Léa Roy", m.from); assertEquals("Été & soleil À 20 heures", m.text)
    }

    @Test fun invitationCoupeeAvantLesBoutons() {
        val m = Texte.lisMail(brut("calendar-notification@google.com", "Invitation: Point", partie("text/plain", "Point équipe\nRépondre pour lea@x.fr\nOui Non Peut-être")))
        assertTrue(m.calendar); assertEquals("Point équipe", m.text)
    }

    @Test fun morceauxSansPerte() {
        for (t in listOf("Un. Deux ! Trois ?", "a".repeat(5000), "mot ".repeat(900), "... Suite. Fin", "")) {
            val l = Texte.morceaux(t, 200)
            assertTrue(l.all { it.length <= 200 })
            assertEquals(t.replace(" ", ""), l.joinToString("").replace(" ", ""))
        }
    }

    @Test fun wavBoutABout() {
        fun wav(n: Int): File = File.createTempFile("son", ".wav").apply {
            val b = java.nio.ByteBuffer.allocate(44 + n).order(java.nio.ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(36 + n)
                .put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(24000).putInt(48000).putShort(2).putShort(16).put("data".toByteArray()).putInt(n)
            repeat(n) { b.put(n.toByte()) }
            writeBytes(b.array())
        }
        val muet = File.createTempFile("muet", ".wav")
        Wav.assemble(listOf(wav(10)), muet, 2)
        assertEquals(44 + 10 + 2 * 48000, muet.readBytes().size); assertEquals(0, muet.readBytes().last().toInt())
        val s = File.createTempFile("total", ".wav")
        Wav.assemble(listOf(wav(10), wav(6)), s)
        val o = s.readBytes()
        assertEquals(60, o.size); assertEquals(16, o[40].toInt()); assertEquals(52, o[4].toInt())
        assertEquals(List(10) { 10 } + List(6) { 6 }, o.drop(44).map { it.toInt() })
    }
}

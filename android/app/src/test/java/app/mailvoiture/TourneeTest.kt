package app.mailvoiture

import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

class FauxCourrier(vararg ids: String) : Courrier {
    val mails = ids.map { Mail(it, "Objet $it", "Objet $it", false, "Paul", "Corps $it. " + "Phrase. ".repeat(300)) }.toMutableList()
    val actions = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile var panne = false
    override fun nonLus(email: String) = mails.toList()
    override fun archive(email: String, id: String) { if (panne) throw ErreurHttp(500, "panne"); actions += "archive $id"; mails.removeAll { it.id == id } }
    override fun corbeille(email: String, id: String) { actions += "corbeille $id"; mails.removeAll { it.id == id } }
    override fun dossiers(email: String) = listOf(Dossier("L1", "Clients"), Dossier("L2", "Factures"))
    override fun range(email: String, id: String, dossier: String) { if (panne) throw ErreurHttp(500, "panne"); actions += "$dossier $id"; mails.removeAll { it.id == id } }
}

@RunWith(RobolectricTestRunner::class)
class TourneeTest {
    private fun reglages(ia: Boolean) = Reglages(ApplicationProvider.getApplicationContext()).apply {
        boites = listOf(Boite("a@x.fr", "Pro", ia)); cleGemini = "cle"
    }

    @Test fun sansIaRienNePartChezGemini() {
        val t = Tournee(reglages(false), FauxCourrier("1", "2"), { _, _, _ -> throw AssertionError("appel interdit") })
        val s = t.texte("a@x.fr", "1", false)
        assertTrue(s, s.startsWith("Vous avez 2 mails non lus. Mail de Paul. Objet : Objet 1. Corps 1.")); assertTrue(s.endsWith("mail complet."))
        assertFalse(t.texte("a@x.fr", "1", true).contains("mail complet"))
    }

    @Test fun dernierDossierUtiliseEnTete() {
        val t = Tournee(reglages(false), FauxCourrier("1", "2"))
        assertEquals(listOf("Clients", "Factures"), t.dossiers("a@x.fr").map { it.nom })
        t.range("a@x.fr", "1", "L2")
        assertEquals(listOf("Factures", "Clients"), t.dossiers("a@x.fr").map { it.nom })
    }

    @Test fun unSeulAppelIaPourLeLot() {
        var n = 0
        val t = Tournee(reglages(true), FauxCourrier("1", "2"), { l, _, _ -> n++; Resumes("Salut.", l.map { "R" + it.id }) })
        assertEquals("Salut. R1", t.texte("a@x.fr", "1", false)); assertEquals("R2", t.texte("a@x.fr", "2", false)); assertEquals(1, n)
    }

    @Test fun iaEnPanneDonneLaLectureNormale() {
        var n = 0
        val t = Tournee(reglages(true), FauxCourrier("1", "2"), { _, _, _ -> n++; throw ErreurHttp(429, "quota") })
        assertTrue(t.texte("a@x.fr", "1", false).contains("Mail de Paul")); t.texte("a@x.fr", "2", false); assertEquals(1, n)
    }

    @Test(expected = IllegalArgumentException::class) fun resumesDecalesRefuses() {
        Debrief.lis(JSONObject("""{"candidates":[{"content":{"parts":[{"text":"{\"intro\":\"\",\"mails\":[\"a\"]}"}]}}]}"""), 2)
    }
}

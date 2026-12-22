package app.mailvoiture

import org.json.JSONObject
import org.jsoup.Jsoup
import java.util.Base64

data class Mail(
    val id: String,
    val subject: String,
    /** Objet réécrit pour être lu à voix haute. */
    val spoken: String,
    val calendar: Boolean,
    val from: String,
    val text: String,
)

/** Nettoyage des mails pour la lecture : même logique que index.html. */
object Texte {
    private val ci = RegexOption.IGNORE_CASE
    private val jours = mapOf(
        "mon" to "lundi", "tue" to "mardi", "wed" to "mercredi", "thu" to "jeudi", "fri" to "vendredi", "sat" to "samedi", "sun" to "dimanche",
        "lun" to "lundi", "mar" to "mardi", "mer" to "mercredi", "jeu" to "jeudi", "ven" to "vendredi", "sam" to "samedi", "dim" to "dimanche",
    )
    private val mois = listOf("janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août", "septembre", "octobre", "novembre", "décembre")
    private val debutMois = listOf("^jan", "^f[eé]v|^feb", "^mar", "^a[pv]r", "^ma[iy]", "^jui?n", "^jui?l", "^a[ou]", "^sep", "^oct", "^nov", "^d[eé]c").map { Regex(it) }
    private val finInvitation = Regex(
        "(R[ée]pondre pour|Reply for|Invitation de Google Agenda|Invitation from Google Calendar|Vous recevez cet e-mail|You are receiving this email|Transf[ée]rer cette invitation|Forwarding this invitation|Afficher tous les d[ée]tails|View all event details|Oui\\s+Non\\s+Peut-[êe]tre)", ci)

    private fun numMois(w: String) = debutMois.indexOfFirst { it.containsMatchIn(w.lowercase()) }
    private fun date(j: String, d: String, m: Int, y: String): String =
        (if (j.isEmpty()) "" else jours[j.lowercase().take(3)] + " ") +
            (if (d.toInt() == 1) "1er" else d.toInt().toString()) + " " + mois[m] + (if (y.isEmpty()) "" else " $y")
    private fun heure(h: Int, m: String) =
        "$h heure" + (if (h > 1) "s" else "") + (if ((m.toIntOrNull() ?: 0) > 0) " ${m.toInt()}" else "")
    private fun valide(d: String, m: String) = m.toInt() in 1..12 && d.toInt() in 1..31

    private val rMail = Regex("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+")
    private val rFuseau = Regex("\\s*\\((?:CET|CEST|UTC[^)]*|GMT[^)]*|PST|PDT|EST|EDT|BST|heure[^)]*)\\)")
    private val rDateFr = Regex("(?:\\b(lun(?:di)?|mar(?:di)?|mer(?:credi)?|jeu(?:di)?|ven(?:dredi)?|sam(?:edi)?|dim(?:anche)?)\\.?,?\\s+)?\\b(\\d{1,2})(?:er)?\\s+(janv|f[ée]vr|mars|avr|mai|juin|juil|ao[uû]t|sept|oct|nov|d[ée]c)[a-zéû]*\\.?(?:,?\\s+(\\d{4}))?", ci)
    private val rDateEn = Regex("(?:\\b(mon|tues?|wed(?:nes)?|thu(?:rs)?|fri|sat(?:ur)?|sun)(?:day)?\\.?,?\\s+)?\\b(january|jan|february|feb|march|mar|april|apr|may|june|jun|july|jul|august|aug|september|sept|sep|october|oct|november|nov|december|dec)\\.?\\s+(\\d{1,2})(?:st|nd|rd|th)?(?:,?\\s+(\\d{4}))?\\b", ci)
    private val rIso = Regex("\\b(20\\d\\d)-(\\d\\d)-(\\d\\d)\\b")
    private val rSlash = Regex("\\b(\\d{1,2})/(\\d{1,2})/(\\d{4}|\\d{2})\\b")
    private val rPoint = Regex("\\b(\\d{1,2})[.-](\\d{1,2})[.-](\\d{4})\\b")
    private val rAmPm = Regex("\\b(\\d{1,2})(?:[:h.](\\d{2}))?\\s?(am|pm)\\b", ci)
    private val rHeure = Regex("\\b([01]?\\d|2[0-3])[:h]([0-5]\\d)\\b")
    private val rHeureSeule = Regex("\\b([01]?\\d|2[0-3])\\s?h\\b")
    private val rPlage = Regex("(heures?(?: \\d+)?)\\s*[–—-]\\s*(?=\\d)")
    private val rVide = Regex("\\s*\\(\\s*\\)")
    private val rLiens = Regex("(lien\\s*){2,}")
    private val rEspaces = Regex("[\\s\\u00A0\\u202F\\uFEFF]+")

    fun normalise(t: String, agenda: Boolean): String {
        fun g(m: MatchResult, n: Int) = m.groupValues[n]
        return t
            .replace(rMail, if (agenda) "" else "adresse e-mail")
            .replace(rFuseau, "")
            .replace(rDateFr) { date(g(it, 1), g(it, 2), numMois(g(it, 3)), g(it, 4)) }
            .replace(rDateEn) { date(g(it, 1), g(it, 3), numMois(g(it, 2)), g(it, 4)) }
            .replace(rIso) { if (valide(g(it, 3), g(it, 2))) date("", g(it, 3), g(it, 2).toInt() - 1, g(it, 1)) else it.value }
            .replace(rSlash) { if (valide(g(it, 1), g(it, 2))) date("", g(it, 1), g(it, 2).toInt() - 1, g(it, 3).let { y -> if (y.length == 2) "20$y" else y }) else it.value }
            .replace(rPoint) { if (valide(g(it, 1), g(it, 2))) date("", g(it, 1), g(it, 2).toInt() - 1, g(it, 3)) else it.value }
            .replace(rAmPm) { heure(g(it, 1).toInt() % 12 + (if (g(it, 3).equals("pm", true)) 12 else 0), g(it, 2)) }
            .replace(rHeure) { heure(g(it, 1).toInt(), g(it, 2)) }
            .replace(rHeureSeule) { heure(g(it, 1).toInt(), "") }
            .replace(rPlage, "$1 à ")
            .replace(rVide, "").replace(Regex("\\s@\\s"), ", ").replace(Regex("\\s·\\s"), ", ")
            .replace(rLiens, "lien ").replace(rEspaces, " ").trim()
    }

    private val rCitation = Regex("\\n(?:Le .{5,200}a écrit|On .{5,200}wrote|-----Original)")

    /** Retire les réponses citées et remplace les adresses web par « lien ». */
    fun nettoie(t: String): String =
        t.split(Regex("\\r?\\n")).filter { !it.startsWith(">") }.joinToString("\n")
            .split(rCitation)[0]
            .replace(Regex("https?://\\S+"), "lien").replace(rEspaces, " ").trim()

    private fun decode(s: String) = String(Base64.getUrlDecoder().decode(s.trimEnd('=')), Charsets.UTF_8)

    private fun sansHtml(h: String): String = Jsoup.parse(h).run {
        select("style,script,title").remove()
        text()
    }

    fun corps(p: JSONObject): String {
        val type = p.optString("mimeType")
        val data = p.optJSONObject("body")?.optString("data").orEmpty()
        if (type == "text/plain" && data.isNotEmpty()) return decode(data)
        p.optJSONArray("parts")?.let { a ->
            for (k in 0 until a.length()) corps(a.getJSONObject(k)).let { if (it.isNotBlank()) return it }
        }
        return if (type == "text/html" && data.isNotEmpty()) sansHtml(decode(data)) else ""
    }

    fun lisMail(m: JSONObject): Mail {
        val p = m.getJSONObject("payload")
        val hs = p.optJSONArray("headers")
        fun h(n: String): String {
            for (k in 0 until (hs?.length() ?: 0)) hs!!.getJSONObject(k).let { if (it.optString("name").equals(n, true)) return it.optString("value") }
            return ""
        }
        val de = h("from")
        val objet = h("subject").ifBlank { "(sans objet)" }
        var b = corps(p).ifBlank { Jsoup.parse(m.optString("snippet")).text() }
        val agenda = Regex("calendar-notification@google", ci).containsMatchIn(de) ||
            Regex("Invitation (?:de|from) Google (?:Agenda|Calendar)", ci).containsMatchIn(b) ||
            Regex("^(updated invitation|invitation mise à jour|invitation|accepted|declined|accepté|refusé)\\s*:", ci).containsMatchIn(objet)
        if (agenda) b = b.split(finInvitation)[0]
        val nom = de.replace(Regex("<.*>"), "").replace("\"", "").trim()
            .ifEmpty { Regex("<([^>]+)>").find(de)?.groupValues?.get(1) ?: "expéditeur inconnu" }
        return Mail(m.getString("id"), objet, normalise(objet, agenda), agenda, nom, normalise(nettoie(b), agenda))
    }

    /** Coupe en morceaux d'au plus [max] caractères, de préférence en fin de phrase. */
    fun morceaux(t: String, max: Int): List<String> {
        val out = mutableListOf<String>()
        var c = ""
        for (m in Regex("[^.!?]+[.!?]*\\s*|[.!?]+\\s*").findAll(t)) {
            if (c.isNotEmpty() && c.length + m.value.length > max) { out += c; c = "" }
            c += m.value
            while (c.length > max) {
                val k = c.lastIndexOf(' ', max - 1).let { if (it < 1) max else it }
                out += c.substring(0, k)
                c = c.substring(k).trimStart()
            }
        }
        if (c.isNotBlank()) out += c
        return out
    }

    /** Début du mail, coupé en fin de phrase. */
    fun debut(t: String, max: Int): String = if (t.length <= max) t else morceaux(t, max).first().trim()
}

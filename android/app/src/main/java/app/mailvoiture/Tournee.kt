package app.mailvoiture

import java.util.concurrent.ConcurrentHashMap

/** Mails chargés et texte à prononcer pour chacun. Appels bloquants. */
class Tournee(
    private val reglages: Reglages,
    private val courrier: Courrier,
    private val resume: (List<Mail>, String, String, Boolean) -> Resumes = Debrief::demande,
    private val horloge: () -> Long = System::currentTimeMillis,
) {
    private class Lot(val mails: List<Mail>, val quand: Long)

    private val lots = ConcurrentHashMap<String, Lot>()
    private val resumes = ConcurrentHashMap<String, String>()
    private val intros = ConcurrentHashMap<String, String>()
    private val echecIa = ConcurrentHashMap<String, Long>()
    private val verrous = ConcurrentHashMap<String, Any>()

    private fun verrou(k: String): Any = verrous.getOrPut(k) { Any() }

    fun mails(source: String, ageMaxMs: Long = 30_000): List<Mail> = synchronized(verrou("liste $source")) {
        lots[source]?.takeIf { horloge() - it.quand < ageMaxMs }?.mails
            ?: courrier.mails(compte(source), estLus(source)).also { lots[source] = Lot(it, horloge()) }
    }

    fun archive(source: String, id: String) { courrier.archive(compte(source), id); retire(source, id) }
    fun corbeille(source: String, id: String) { courrier.corbeille(compte(source), id); retire(source, id) }

    fun range(source: String, id: String, dossier: String) {
        courrier.range(compte(source), id, dossier)
        reglages.recents = listOf(dossier) + reglages.recents
        retire(source, id)
    }

    private val dossiers = ConcurrentHashMap<String, List<Dossier>>()

    /** Dossiers Gmail, les derniers utilisés d'abord : moins à chercher en conduisant. */
    fun dossiers(source: String): List<Dossier> {
        val r = reglages.recents
        return dossiers.getOrPut(compte(source)) { courrier.dossiers(compte(source)) }.sortedBy { d -> r.indexOf(d.id).let { if (it < 0) Int.MAX_VALUE else it } }
    }

    private fun retire(source: String, id: String) = synchronized(verrou("liste $source")) {
        lots[source]?.let { l -> lots[source] = Lot(l.mails.filter { it.id != id }, l.quand) }
    }

    fun texte(source: String, id: String, complet: Boolean): String {
        val liste = mails(source, Long.MAX_VALUE)
        val x = liste.find { it.id == id } ?: return "Ce mail n’est plus dans la boîte de réception."
        val premier = liste.first().id == id
        if (!complet && reglages.cleGemini.isNotBlank() && reglages.boites.any { it.email == compte(source) && it.ia }) {
            prepareResumes(source, liste, id)
            resumes[id]?.let { return (if (premier) intros[source].orEmpty() + " " else "") + it }
        }
        val annonce = if (premier && !complet && liste.size > 1) "Vous avez ${liste.size} mails ${if (estLus(source)) "déjà lus" else "non lus"}. " else ""
        val entete = if (x.calendar) "Invitation Google Agenda de ${x.from}. ${x.spoken}. " else "Mail de ${x.from}. Objet : ${x.spoken}. "
        val corps = if (complet) x.text else Texte.debut(x.text, 1200)
        return annonce + entete + corps + if (corps.length < x.text.length) " Pour la suite, choisissez mail complet." else ""
    }

    /** Un seul appel à l'IA pour tout le lot, afin de ménager le quota gratuit. */
    private fun prepareResumes(source: String, liste: List<Mail>, id: String) = synchronized(verrou("ia $source")) {
        if (resumes.containsKey(id) || horloge() - (echecIa[source] ?: -REPOS_IA) < REPOS_IA) return
        val manquants = liste.dropWhile { it.id != id }.filter { !resumes.containsKey(it.id) }.take(12)
        try {
            val r = resume(manquants, reglages.prenom, reglages.cleGemini, estLus(source))
            manquants.forEachIndexed { k, m -> r.mails[k].takeIf { it.isNotBlank() }?.let { resumes[m.id] = it } }
            intros[source] = r.intro
        } catch (e: Exception) {
            if (e is InterruptedException || Thread.currentThread().isInterrupted) throw e
            echecIa[source] = horloge()
        }
    }

    companion object {
        private const val REPOS_IA = 300_000L
        private const val LUS = "lus:"

        /** Une source est une adresse (mails non lus) ou « lus:adresse » (mails déjà lus de la même boîte). */
        fun dejaLus(email: String) = LUS + email
        fun estLus(source: String) = source.startsWith(LUS)
        fun compte(source: String) = source.removePrefix(LUS)
    }
}

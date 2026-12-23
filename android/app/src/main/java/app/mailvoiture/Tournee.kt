package app.mailvoiture

import java.util.concurrent.ConcurrentHashMap

/** Mails chargés et texte à prononcer pour chacun. Appels bloquants. */
class Tournee(
    private val reglages: Reglages,
    private val courrier: Courrier,
    private val resume: (List<Mail>, String, String) -> Resumes = Debrief::demande,
    private val horloge: () -> Long = System::currentTimeMillis,
) {
    private class Lot(val mails: List<Mail>, val quand: Long)

    private val lots = ConcurrentHashMap<String, Lot>()
    private val resumes = ConcurrentHashMap<String, String>()
    private val intros = ConcurrentHashMap<String, String>()
    private val echecIa = ConcurrentHashMap<String, Long>()
    private val verrous = ConcurrentHashMap<String, Any>()

    private fun verrou(k: String): Any = verrous.getOrPut(k) { Any() }

    fun mails(email: String, ageMaxMs: Long = 30_000): List<Mail> = synchronized(verrou("liste $email")) {
        lots[email]?.takeIf { horloge() - it.quand < ageMaxMs }?.mails
            ?: courrier.nonLus(email).also { lots[email] = Lot(it, horloge()) }
    }

    fun archive(email: String, id: String) { courrier.archive(email, id); retire(email, id) }
    fun corbeille(email: String, id: String) { courrier.corbeille(email, id); retire(email, id) }

    fun range(email: String, id: String, dossier: String) {
        courrier.range(email, id, dossier)
        reglages.recents = listOf(dossier) + reglages.recents
        retire(email, id)
    }

    private val dossiers = ConcurrentHashMap<String, List<Dossier>>()

    /** Dossiers Gmail, les derniers utilisés d'abord : moins à chercher en conduisant. */
    fun dossiers(email: String): List<Dossier> {
        val r = reglages.recents
        return dossiers.getOrPut(email) { courrier.dossiers(email) }.sortedBy { d -> r.indexOf(d.id).let { if (it < 0) Int.MAX_VALUE else it } }
    }

    private fun retire(email: String, id: String) = synchronized(verrou("liste $email")) {
        lots[email]?.let { l -> lots[email] = Lot(l.mails.filter { it.id != id }, l.quand) }
    }

    fun texte(email: String, id: String, complet: Boolean): String {
        val liste = mails(email, Long.MAX_VALUE)
        val x = liste.find { it.id == id } ?: return "Ce mail n’est plus dans la boîte de réception."
        val premier = liste.first().id == id
        if (!complet && reglages.cleGemini.isNotBlank() && reglages.boites.any { it.email == email && it.ia }) {
            prepareResumes(email, liste, id)
            resumes[id]?.let { return (if (premier) intros[email].orEmpty() + " " else "") + it }
        }
        val compte = if (premier && !complet && liste.size > 1) "Vous avez ${liste.size} mails non lus. " else ""
        val entete = if (x.calendar) "Invitation Google Agenda de ${x.from}. ${x.spoken}. " else "Mail de ${x.from}. Objet : ${x.spoken}. "
        val corps = if (complet) x.text else Texte.debut(x.text, 1200)
        return compte + entete + corps + if (corps.length < x.text.length) " Pour la suite, choisissez mail complet." else ""
    }

    /** Un seul appel à l'IA pour tout le lot, afin de ménager le quota gratuit. */
    private fun prepareResumes(email: String, liste: List<Mail>, id: String) = synchronized(verrou("ia $email")) {
        if (resumes.containsKey(id) || horloge() - (echecIa[email] ?: -REPOS_IA) < REPOS_IA) return
        val manquants = liste.dropWhile { it.id != id }.filter { !resumes.containsKey(it.id) }.take(12)
        try {
            val r = resume(manquants, reglages.prenom, reglages.cleGemini)
            manquants.forEachIndexed { k, m -> r.mails[k].takeIf { it.isNotBlank() }?.let { resumes[m.id] = it } }
            intros[email] = r.intro
        } catch (e: Exception) {
            if (e is InterruptedException || Thread.currentThread().isInterrupted) throw e
            echecIa[email] = horloge()
        }
    }

    private companion object { const val REPOS_IA = 300_000L }
}

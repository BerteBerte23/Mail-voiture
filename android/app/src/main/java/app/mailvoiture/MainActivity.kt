package app.mailvoiture

import android.accounts.AccountManager
import android.app.Activity
import android.app.SearchManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Bundle
import android.provider.MediaStore
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.android.gms.auth.api.identity.Identity
import com.google.common.util.concurrent.ListenableFuture
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Réglages, à faire à l'arrêt. La lecture se passe dans CarService. */
class MainActivity : Activity() {
    private class Ligne(val choix: Button, val nom: EditText, val ia: CheckBox, val etat: TextView) { var email = "" }

    private lateinit var reglages: Reglages
    private lateinit var voix: Voix
    private lateinit var gmail: Gmail
    private lateinit var lignes: List<Ligne>
    private lateinit var prenom: EditText
    private lateinit var cle: EditText
    private lateinit var listeVoix: Spinner
    private lateinit var listeVitesse: Spinner
    private lateinit var listeAttente: Spinner
    private var nomsVoix = listOf("")
    private val fond = Executors.newCachedThreadPool()
    private var futur: ListenableFuture<MediaController>? = null
    private var essai: MediaPlayer? = null
    private var enCours = -1

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enCours = b?.getInt("enCours", -1) ?: -1
        reglages = Reglages(this)
        voix = Voix(this, reglages, "exemple")
        gmail = Gmail(this)
        setContentView(ecran())
        chargeVoix()
        lignes.filter { it.email.isNotEmpty() }.forEach { verifie(it) }
    }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putInt("enCours", enCours) }

    override fun onStart() {
        super.onStart()
        futur = MediaController.Builder(this, SessionToken(this, ComponentName(this, CarService::class.java))).buildAsync()
    }

    override fun onResume() { super.onResume(); recherche() }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i) }

    /** Demande vocale de l'assistant : lit la boîte nommée, sinon la dernière écoutée. */
    private fun recherche() {
        if (intent?.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return
        val q = intent.getStringExtra(SearchManager.QUERY).orEmpty()
        intent = Intent()
        avecLecteur { c ->
            c.setMediaItem(MediaItem.Builder().setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(q).build()).build())
            c.prepare(); c.play()
        }
    }

    override fun onStop() {
        enregistre()
        futur?.let { MediaController.releaseFuture(it) }
        super.onStop()
    }

    override fun onDestroy() {
        essai?.release()
        voix.ferme()
        fond.shutdownNow()
        super.onDestroy()
    }

    // --- Écran ---

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private fun ecran(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(32)) }
        fun <T : View> pose(v: T): T { col.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }); return v }
        fun titre(t: String) = pose(TextView(this).apply { text = t; textSize = 20f; setPadding(0, dp(16), 0, 0) })
        fun note(t: String) = pose(TextView(this).apply { text = t; alpha = .75f; setTextIsSelectable(true) })
        fun champ(t: String, v: String, secret: Boolean = false) = pose(EditText(this).apply {
            hint = t; setText(v); isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_CAP_WORDS
        })
        fun bouton(t: String, f: () -> Unit) = pose(Button(this).apply { text = t; isAllCaps = false; minHeight = dp(56); setOnClickListener { f() } })

        titre("Boîtes Gmail")
        val boites = reglages.boites
        lignes = (0..2).map { k ->
            val x = boites.getOrNull(k)
            Ligne(bouton("") { choisis(k) }, champ("Nom affiché (Perso, Pro…)", x?.nom.orEmpty()),
                pose(CheckBox(this).apply { text = "Débrief par IA"; isChecked = x?.ia == true }), note(""))
                .also { l ->
                    l.email = x?.email.orEmpty(); affiche(l, k, "")
                    l.choix.setOnLongClickListener { l.email = ""; l.nom.setText(""); l.ia.isChecked = false; affiche(l, k, ""); enregistre(); true }
                }
        }
        note("Appui long sur une adresse pour la retirer.")
        note("Avec l’offre gratuite de Gemini, Google peut exploiter les mails envoyés : évite le débrief IA pour la boîte professionnelle.")

        titre("Débrief par IA")
        cle = champ("Clé Gemini (aistudio.google.com/apikey)", reglages.cleGemini, true)
        prenom = champ("Ton prénom", reglages.prenom)

        titre("Voix")
        listeVoix = pose(Spinner(this))
        listeVitesse = pose(Spinner(this))
        listeVitesse.adapter = liste(VITESSES.map { "Vitesse $it" })
        listeVitesse.setSelection(VITESSES.indexOf(reglages.vitesse).coerceAtLeast(0))
        bouton("Écouter un exemple") { exemple() }

        titre("Lecture")
        note("Après chaque mail, temps laissé pour archiver, classer ou supprimer. Sans choix, le mail reste dans la boîte.")
        listeAttente = pose(Spinner(this))
        listeAttente.adapter = liste(ATTENTES.map { if (it == 0) "Enchaîner sans attendre" else "Attendre $it secondes" })
        listeAttente.setSelection(ATTENTES.indexOf(reglages.attente).coerceAtLeast(0))
        bouton("▶ / ⏸  Lire sur ce téléphone") { lis() }
        note("Dans la voiture : ouvre « Mails auto » depuis l’écran Android Auto. Rien à toucher ici.")

        titre("Informations pour Google Cloud")
        note("Nom du package : $packageName\nEmpreinte SHA-1 : ${empreinte()}")
        return ScrollView(this).apply { fitsSystemWindows = true; addView(col) }
    }

    private fun liste(l: List<String>) = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, l)

    private fun affiche(l: Ligne, k: Int, etat: String) {
        l.choix.text = l.email.ifEmpty { "Choisir la boîte ${k + 1}" }
        l.etat.text = etat
        l.etat.visibility = if (etat.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun enregistre() {
        reglages.boites = lignes.filter { it.email.isNotEmpty() }.distinctBy { it.email }
            .map { Boite(it.email, it.nom.text.toString().trim(), it.ia.isChecked) }
        reglages.cleGemini = cle.text.toString().trim()
        reglages.prenom = prenom.text.toString().trim()
        reglages.voix = nomsVoix.getOrElse(listeVoix.selectedItemPosition) { reglages.voix }
        reglages.attente = ATTENTES.getOrElse(listeAttente.selectedItemPosition) { 10 }
        reglages.vitesse = VITESSES.getOrElse(listeVitesse.selectedItemPosition) { 1f }
    }

    private fun empreinte(): String {
        val sig = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        return sig?.firstOrNull()?.let { s -> MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString(":") { "%02X".format(it) } } ?: "indisponible"
    }

    // --- Connexion Google ---

    private fun choisis(k: Int) {
        enCours = k
        startActivityForResult(AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"), null, null, null, null), CHOIX)
    }

    private fun verifie(l: Ligne, demander: Boolean = false) {
        val k = lignes.indexOf(l)
        val email = l.email
        affiche(l, k, "Vérification…")
        Identity.getAuthorizationClient(this).authorize(Gmail.demande(email))
            .addOnSuccessListener(this) { r ->
                val pi = r.pendingIntent
                if (r.hasResolution() && pi != null) {
                    affiche(l, k, "À autoriser : appuie sur l’adresse.")
                    if (demander) { enCours = k; startIntentSenderForResult(pi.intentSender, ACCORD, null, 0, 0, 0) }
                } else fond.execute {
                    val m = try { gmail.adresse(email); "Connectée ✓" } catch (e: Exception) { "Échec : ${e.message}" }
                    runOnUiThread { if (!isDestroyed && l.email == email) affiche(l, k, m) }
                }
            }
            .addOnFailureListener(this) { affiche(l, k, "Échec : ${it.message}\nVérifie l’identifiant Android dans Google Cloud (bas de page).") }
    }

    @Deprecated("Suffisant pour une activité simple")
    override fun onActivityResult(code: Int, res: Int, data: Intent?) {
        super.onActivityResult(code, res, data)
        val l = lignes.getOrNull(enCours) ?: return
        if (code == CHOIX && res == RESULT_OK) {
            l.email = data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME) ?: return
            enregistre()
            verifie(l, true)
        }
        if (code == ACCORD) {
            try { Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data); verifie(l) }
            catch (e: Exception) { affiche(l, enCours, "Autorisation non accordée : ${e.message}") }
        }
    }

    // --- Voix et lecture ---

    private fun chargeVoix() = fond.execute {
        val v = voix.voixFrancaises()
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            nomsVoix = listOf("") + v.map { it.name }
            listeVoix.adapter = liste(listOf("Voix par défaut du téléphone") + v.map { it.name + if (it.isNetworkConnectionRequired) " (en ligne)" else "" })
            listeVoix.setSelection(nomsVoix.indexOf(reglages.voix).coerceAtLeast(0))
        }
    }

    private fun exemple() {
        enregistre()
        fond.execute {
            try {
                val f = voix.fichier("Bonjour, voici un exemple de voix pour la lecture de tes mails.")
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    essai?.release()
                    essai = MediaPlayer().apply { setDataSource(f.path); prepare(); start() }
                }
            } catch (e: Exception) { runOnUiThread { Toast.makeText(this, e.message, Toast.LENGTH_LONG).show() } }
        }
    }

    private fun avecLecteur(f: (MediaController) -> Unit) {
        val x = futur ?: return
        x.addListener({ runCatching { x.get() }.getOrNull()?.let(f) }, mainExecutor)
    }

    private fun lis() {
        enregistre()
        avecLecteur { c ->
            if (c.isPlaying) c.pause()
            else {
                if (c.mediaItemCount == 0 || c.playbackState == Player.STATE_ENDED) c.setMediaItem(MediaItem.Builder().setMediaId("").build())
                c.prepare(); c.play()
            }
        }
    }

    private companion object {
        const val CHOIX = 1
        const val ACCORD = 2
        val ATTENTES = listOf(10, 0, 5, 15, 20, 30)
        val VITESSES = listOf(1f, 0.9f, 1.15f, 1.3f, 1.5f)
    }
}

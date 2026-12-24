package app.mailvoiture

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Présente les boîtes mail à Android Auto comme des listes de lecture. */
@OptIn(UnstableApi::class)
class CarService : MediaLibraryService() {
    private lateinit var reglages: Reglages
    private lateinit var tournee: Tournee
    private lateinit var voix: Voix
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaLibrarySession
    private val fond = MoreExecutors.listeningDecorator(Executors.newCachedThreadPool())
    private var derniereAction = 0L

    override fun onCreate() {
        super.onCreate()
        reglages = Reglages(this)
        tournee = Tournee(reglages, courrier?.invoke() ?: Gmail(this))
        voix = Voix(this, reglages, "mails")
        // L'audio d'un mail est fabriqué au moment où le lecteur le demande ; le suivant est préparé d'avance.
        val source = ResolvingDataSource.Factory(DefaultDataSource.Factory(this)) { spec ->
            if (spec.uri.scheme == "mail") spec.withUri(Uri.fromFile(audio(Piste.lis(spec.uri.lastPathSegment!!)))) else spec
        }
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(source))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        session = MediaLibrarySession.Builder(this, player, Rappels())
            .setSessionActivity(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setMediaButtonPreferences(boutonsLecture)
            .build()
        veille.post(ronde)
    }

    private fun audio(p: Piste) = reglages.attente.let { s ->
        if (p is Piste.UnMail && s > 0) voix.fichier(texte(p) + " Que fait-on de ce mail ?", s) else voix.fichier(texte(p))
    }

    override fun onGetSession(c: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        veille.removeCallbacks(ronde)
        session.release()
        player.release()
        fond.shutdownNow()
        voix.ferme()
        super.onDestroy()
    }

    private fun texte(p: Piste): String = when (p) {
        is Piste.Info -> p.message
        is Piste.UnMail -> try { tournee.texte(p.email, p.id, p.complet) } catch (e: ErreurHttp) { message(e) } catch (e: ConnexionRequise) { message(e) }
    }

    private fun message(e: Throwable): String = when {
        e is ConnexionRequise -> "Boîte à reconnecter depuis le téléphone, à l’arrêt."
        e is ErreurHttp && e.code == 403 -> "Accès à Gmail refusé. Vérifiez les réglages sur le téléphone, à l’arrêt."
        else -> "Connexion à Gmail impossible pour le moment."
    }

    // Les trois premiers gardent toujours la même place, pour les trouver sans regarder.
    private val classement = listOf(
        bouton(ARCHIVER, "Archiver", R.drawable.ic_archive),
        bouton(CORBEILLE, "Corbeille", R.drawable.ic_trash),
        bouton(DOSSIER, "Dossier", R.drawable.ic_folder),
    )
    private val boutonsLecture = classement + bouton(COMPLET, "Mail complet", R.drawable.ic_full)
    private val boutonsChoix = classement + bouton(LAISSER, "Laisser dans la boîte", R.drawable.ic_keep)

    // --- Temps de décision à la fin de chaque mail ---

    private class Choix(val id: String, val avant: MediaMetadata)
    private var choix: Choix? = null
    private var affiche: String? = null
    private val veille = Handler(Looper.getMainLooper())
    private val ronde = object : Runnable {
        override fun run() { surveille(); veille.postDelayed(this, 400) }
    }

    private fun courant() = player.currentMediaItem?.let { runCatching { Piste.lis(it.mediaId) }.getOrNull() } as? Piste.UnMail

    private fun surveille() {
        val item = player.currentMediaItem
        val p = courant()
        // L'onglet « Classer » concerne le mail en cours : il suit la lecture.
        if (p?.id != affiche) { affiche = p?.id; session.notifyChildrenChanged(CLASSER, Int.MAX_VALUE, null) }
        val s = reglages.attente * 1000L
        val fin = p != null && s > 0 && player.duration != C.TIME_UNSET && player.duration - player.currentPosition <= s
        if (fin && choix?.id != item!!.mediaId) {
            finChoix()
            demande(item, "Archiver, corbeille, dossier ou laisser ?")
        } else if (!fin && choix != null && !dossierDemande) finChoix()
        if (dossierDemande && (player.playWhenReady || choix?.id != item?.mediaId)) dossierDemande = false
    }

    private var dossierDemande = false

    private fun demande(item: MediaItem, titre: String) {
        val avant = choix?.takeIf { it.id == item.mediaId }?.avant ?: item.mediaMetadata
        choix = Choix(item.mediaId, avant)
        titre(item.mediaId, avant.buildUpon().setTitle(titre).setArtist(avant.title).build())
        session.setMediaButtonPreferences(boutonsChoix)
    }

    private fun finChoix() {
        val c = choix ?: return
        choix = null
        titre(c.id, c.avant)
        session.setMediaButtonPreferences(boutonsLecture)
    }

    /** Change seulement le texte affiché : la lecture continue sans coupure. */
    private fun titre(id: String, m: MediaMetadata) {
        for (k in 0 until player.mediaItemCount) player.getMediaItemAt(k).let {
            if (it.mediaId == id) player.replaceMediaItem(k, it.buildUpon().setMediaMetadata(m).build())
        }
    }

    private fun bouton(action: String, nom: String, icone: Int) = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
        .setCustomIconResId(icone).setDisplayName(nom).setSessionCommand(SessionCommand(action, Bundle.EMPTY))
        .setSlots(CommandButton.SLOT_OVERFLOW).build()

    // --- Éléments affichés dans la voiture ---

    private fun image(res: String) = Uri.parse("android.resource://$packageName/drawable/$res")

    private fun dossier(id: String, titre: String) = MediaItem.Builder().setMediaId(id).setMediaMetadata(
        MediaMetadata.Builder().setTitle(titre).setIsBrowsable(true).setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).setArtworkUri(image("ic_mail")).build()).build()

    private fun onglet() = dossier(CLASSER, "Classer").let { d ->
        d.buildUpon().setMediaMetadata(d.mediaMetadata.buildUpon().setArtworkUri(image("ic_folder")).setExtras(Bundle().apply {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
        }).build()).build()
    }

    private fun piste(p: Piste, titre: String, sousTitre: String, album: String) = MediaItem.Builder()
        .setMediaId(p.code()).setUri(Uri.Builder().scheme("mail").authority("lecture").appendPath(p.code()).build())
        .setMediaMetadata(MediaMetadata.Builder().setTitle(titre).setArtist(sousTitre).setAlbumTitle(album)
            .setIsBrowsable(false).setIsPlayable(true).setArtworkUri(image("cover")).build()).build()

    private fun info(m: String) = piste(Piste.Info(m), m, "Mails auto", "")

    private fun tuile(action: String, titre: String, image: String, objet: String) = MediaItem.Builder().setMediaId("$TUILE$action")
        .setMediaMetadata(MediaMetadata.Builder().setTitle(titre).setArtist(objet)
            .setIsBrowsable(false).setIsPlayable(true).setArtworkUri(image(image)).build()).build()

    /** Grandes tuiles de l'onglet « Classer », pour le mail en cours. */
    private fun tuiles(p: Piste.UnMail?): List<MediaItem> {
        if (p == null) return listOf(info("Lancez d’abord la lecture d’un mail."))
        val objet = runCatching { tournee.mails(p.email, Long.MAX_VALUE) }.getOrNull()?.find { it.id == p.id }?.subject.orEmpty()
        val dossiers = try { tournee.dossiers(p.email) } catch (e: IOException) { emptyList() }
        return listOf(
            tuile(ARCHIVER, "Archiver", "tuile_archiver", objet),
            tuile(CORBEILLE, "Corbeille", "tuile_corbeille", objet),
            tuile(LAISSER, "Laisser", "tuile_laisser", objet),
        ) + dossiers.map { tuile("$DOSSIER|${it.id}", it.nom, "tuile_dossier", objet) }
    }

    private fun agit(action: String, p: Piste.UnMail) = when {
        action == ARCHIVER -> tournee.archive(p.email, p.id)
        action == CORBEILLE -> tournee.corbeille(p.email, p.id)
        action.startsWith("$DOSSIER|") -> tournee.range(p.email, p.id, action.removePrefix("$DOSSIER|"))
        else -> Unit
    }

    /** Un double appui ne doit pas emporter aussi le mail suivant. */
    private fun doubleAppui(): Boolean {
        val t = SystemClock.elapsedRealtime()
        if (derniereAction != 0L && t - derniereAction < ANTI_DOUBLE_MS) return true
        derniereAction = t
        return false
    }

    /** Tuile choisie : on agit sur le mail en cours, puis on lit le suivant. */
    private fun choisitTuile(action: String): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val p = courant() ?: return Futures.immediateFuture(depuis(listOf(info("Lancez d’abord la lecture d’un mail.")), 0))
        val k = player.currentMediaItemIndex
        finChoix()
        val liste = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }
        if (doubleAppui()) return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(liste, k, player.currentPosition))
        return fond.submit(Callable {
            try {
                agit(action, p)
                if (action != LAISSER) mainExecutor.execute { session.notifyChildrenChanged(BOITE + p.email, Int.MAX_VALUE, null) }
                val garde = if (action == LAISSER) k + 1 else k
                val l = if (action == LAISSER) liste else liste.filterIndexed { n, _ -> n != k }
                // Les mails précédents restent accessibles avec le bouton « précédent ».
                if (garde < l.size) depuis(l, garde) else depuis(listOf(info("C’était le dernier mail.")), 0)
            } catch (e: IOException) {
                depuis(liste.take(k) + info("Action impossible. " + message(e)) + liste.drop(k), k)
            } finally { derniereAction = SystemClock.elapsedRealtime() }
        })
    }

    private fun pistes(b: Boite, source: String, ageMax: Long = 30_000): List<MediaItem> = try {
        tournee.mails(source, ageMax).map { piste(Piste.UnMail(source, it.id, false), it.subject, it.from, b.libelle) }
            .ifEmpty { listOf(info("Aucun mail ${if (Tournee.estLus(source)) "déjà lu" else "non lu"} dans ${b.libelle}.")) }
    } catch (e: IOException) { listOf(info(message(e))) }

    /** Contenu affiché d'une boîte : le dossier « Déjà lus », puis les mails non lus. */
    private fun contenu(b: Boite, source: String): List<MediaItem> =
        (if (Tournee.estLus(source)) emptyList() else listOf(dossierLus(b))) + pistes(b, source)

    private fun dossierLus(b: Boite) = dossier(BOITE + Tournee.dejaLus(b.email), "Déjà lus (${b.libelle})")

    private fun boite(source: String) = reglages.boites.find { it.email == Tournee.compte(source) }

    private fun choisit(id: String, recherche: String?): MediaSession.MediaItemsWithStartPosition {
        val boites = reglages.boites
        val p = runCatching { Piste.lis(id) }.getOrNull()
        if (p is Piste.Info) return depuis(listOf(info(p.message)), 0)
        val demandee = (p as? Piste.UnMail)?.email ?: id.removePrefix(BOITE)
        val connue = boite(demandee)
        val b = connue
            ?: recherche?.takeIf { it.isNotBlank() }?.let { r -> boites.find { r.contains(it.libelle, true) } }
            ?: boites.find { it.email == reglages.derniere } ?: boites.firstOrNull()
            ?: return depuis(listOf(info(SANS_BOITE)), 0)
        reglages.derniere = b.email
        // Un mail choisi dans la liste doit être retrouvé même si elle a été chargée il y a un moment.
        val l = pistes(b, if (connue != null) demandee else b.email, if (p != null) Long.MAX_VALUE else 30_000)
        return depuis(l, l.indexOfFirst { it.mediaId == id }.coerceAtLeast(0))
    }

    private fun depuis(l: List<MediaItem>, k: Int) = MediaSession.MediaItemsWithStartPosition(l, k, C.TIME_UNSET)

    private inner class Rappels : MediaLibrarySession.Callback {
        /** Seuls Android Auto et le système ont accès aux mails, pas les autres applications. */
        override fun onConnect(s: MediaSession, c: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            if (c.packageName != packageName && !c.isTrusted && !s.isMediaNotificationController(c) && c.packageName !in AUTORISES)
                return MediaSession.ConnectionResult.reject()
            val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
            (boutonsLecture + boutonsChoix).distinctBy { it.sessionCommand }.forEach { cmds.add(it.sessionCommand!!) }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(s).setAvailableSessionCommands(cmds.build()).build()
        }

        override fun onGetLibraryRoot(s: MediaLibrarySession, c: MediaSession.ControllerInfo, params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> {
            val extras = Bundle().apply {
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            }
            return Futures.immediateFuture(LibraryResult.ofItem(dossier(RACINE, "Mails auto"), LibraryParams.Builder().setExtras(extras).build()))
        }

        override fun onGetItem(s: MediaLibrarySession, c: MediaSession.ControllerInfo, id: String): ListenableFuture<LibraryResult<MediaItem>> = fond.submit(Callable {
            val source = id.removePrefix(BOITE)
            val b = if (id.startsWith(BOITE)) boite(source) else null
            when {
                id == RACINE -> LibraryResult.ofItem(dossier(RACINE, "Mails auto"), null)
                b != null -> LibraryResult.ofItem(if (Tournee.estLus(source)) dossierLus(b) else dossier(id, b.libelle), null)
                id == CLASSER -> LibraryResult.ofItem(onglet(), null)
                else -> choisit(id, null).mediaItems.find { it.mediaId == id }?.let { LibraryResult.ofItem(it, null) }
                    ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            }
        })

        override fun onGetChildren(s: MediaLibrarySession, c: MediaSession.ControllerInfo, parent: String, page: Int, taille: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val p = courant()
            return fond.submit(Callable {
            val boites = reglages.boites
            val l = when {
                parent == CLASSER -> tuiles(p)
                parent == RACINE && boites.isEmpty() -> listOf(dossier(REGLER, "À configurer"))
                parent == RACINE -> boites.map { dossier(BOITE + it.email, it.libelle) } + onglet()
                parent == REGLER -> listOf(info(SANS_BOITE))
                else -> parent.removePrefix(BOITE).let { src -> boite(src)?.let { contenu(it, src) } } ?: return@Callable LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            }
            LibraryResult.ofItemList(l.drop((page.toLong() * taille).coerceAtMost(l.size.toLong()).toInt()).take(taille), params)
            })
        }

        override fun onSetMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>, debut: Int, pos: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val m = items.getOrNull(debut) ?: items.firstOrNull()
            val id = m?.mediaId.orEmpty()
            if (id.startsWith(TUILE)) return choisitTuile(id.removePrefix(TUILE))
            return fond.submit(Callable { choisit(id, m?.requestMetadata?.searchQuery) })
        }

        override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> = fond.submit(Callable {
            items.flatMap { choisit(it.mediaId, it.requestMetadata.searchQuery).mediaItems }.toMutableList()
        })

        override fun onPlaybackResumption(s: MediaSession, c: MediaSession.ControllerInfo, lecture: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
            fond.submit(Callable { choisit("", null) })

        override fun onCustomCommand(s: MediaSession, c: MediaSession.ControllerInfo, cmd: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            val p = courant()
                ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
            val rapide: (() -> Unit)? = when (cmd.customAction) {
                COMPLET -> { { litComplet(p) } }
                LAISSER -> { { laisse() } }
                // Aucune appli média ne peut ouvrir un onglet elle-même : on attend que le dossier soit choisi.
                DOSSIER -> { { player.pause(); dossierDemande = true; demande(player.currentMediaItem!!, "Choisis le dossier dans l’onglet Classer") } }
                else -> null
            }
            if (rapide != null) { rapide(); return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS)) }
            if (doubleAppui()) return Futures.immediateFuture(SessionResult(SessionError.INFO_CANCELLED))
            val res = fond.submit(Callable { agit(cmd.customAction, p) })
            return Futures.transform(
                Futures.catching(Futures.transform(res, { null as Throwable? }, MoreExecutors.directExecutor()), Exception::class.java, { it }, MoreExecutors.directExecutor()),
                { erreur ->
                    derniereAction = SystemClock.elapsedRealtime()
                    if (erreur == null) {
                        retire(p)
                        session.notifyChildrenChanged(BOITE + p.email, Int.MAX_VALUE, null)
                        SessionResult(SessionResult.RESULT_SUCCESS)
                    } else {
                        // Rien n'a été déplacé : on le dit et le mail reste dans la liste.
                        annonce("Action impossible. " + message(erreur))
                        SessionResult(SessionError.ERROR_IO)
                    }
                }, mainExecutor)
        }
    }

    /** Le mail reste dans la boîte, non lu. */
    private fun laisse() {
        if (!player.hasNextMediaItem()) player.addMediaItem(info("C’était le dernier mail."))
        player.seekToNextMediaItem()
        relance()
    }

    private fun relance() { player.prepare(); player.play() }

    private fun annonce(m: String) {
        val k = player.currentMediaItemIndex + 1
        player.addMediaItem(k, info(m))
        player.seekTo(k, 0)
        relance()
    }

    private fun litComplet(p: Piste.UnMail) {
        finChoix()
        if (p.complet) { player.seekTo(0); relance(); return }
        val k = player.currentMediaItemIndex
        val md = player.currentMediaItem!!.mediaMetadata
        player.addMediaItem(k + 1, piste(p.copy(complet = true), md.title.toString(), md.artist.toString(), md.albumTitle.toString()))
        player.seekTo(k + 1, 0)
        player.removeMediaItem(k)
        relance()
    }

    private fun retire(p: Piste.UnMail) {
        val enCours = courant() == p
        for (k in player.mediaItemCount - 1 downTo 0) {
            val q = runCatching { Piste.lis(player.getMediaItemAt(k).mediaId) }.getOrNull() as? Piste.UnMail
            if (q?.id != p.id || q.email != p.email) continue
            if (k == player.mediaItemCount - 1 && k == player.currentMediaItemIndex) player.addMediaItem(info("C’était le dernier mail."))
            player.removeMediaItem(k)
        }
        // Après la fin du dernier mail, ou une pause, le lecteur ne repart pas tout seul.
        if (enCours) { if (player.playbackState == Player.STATE_ENDED) player.seekTo(player.currentMediaItemIndex, 0); relance() }
    }

    companion object {
        const val RACINE = "racine"
        const val BOITE = "boite|"
        const val ARCHIVER = "app.mailvoiture.ARCHIVER"
        const val CORBEILLE = "app.mailvoiture.CORBEILLE"
        const val DOSSIER = "app.mailvoiture.DOSSIER"
        const val LAISSER = "app.mailvoiture.LAISSER"
        const val CLASSER = "classer"
        const val TUILE = "tuile|"
        const val COMPLET = "app.mailvoiture.COMPLET"
        private const val REGLER = "regler"
        private const val SANS_BOITE = "Ajoutez d’abord une boîte Gmail dans l’application, sur le téléphone."
        private const val ANTI_DOUBLE_MS = 1500L
        private val AUTORISES = setOf(
            "com.google.android.projection.gearhead", // Android Auto
            "com.google.android.googlequicksearchbox", // Assistant
            "com.google.android.bluetooth", "com.android.bluetooth", "com.android.systemui",
            MediaSession.ControllerInfo.LEGACY_CONTROLLER_PACKAGE_NAME, // boutons du volant ou du casque
        )

        /** Remplacé dans les tests. */
        internal var courrier: (() -> Courrier)? = null
    }
}

/** Identifiant d'une piste : un mail, ou un simple message parlé. */
sealed interface Piste {
    data class UnMail(val email: String, val id: String, val complet: Boolean) : Piste
    data class Info(val message: String) : Piste

    fun code(): String = when (this) {
        is UnMail -> "mail|$email|$id|${if (complet) 1 else 0}"
        is Info -> "info|$message"
    }

    companion object {
        fun lis(c: String): Piste {
            if (c.startsWith("info|")) return Info(c.removePrefix("info|"))
            val p = c.split('|')
            require(p.size == 4 && p[0] == "mail")
            return UnMail(p[1], p[2], p[3] == "1")
        }
    }
}

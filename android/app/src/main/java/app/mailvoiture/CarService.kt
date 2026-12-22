package app.mailvoiture

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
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
            if (spec.uri.scheme == "mail") spec.withUri(Uri.fromFile(voix.fichier(texte(Piste.lis(spec.uri.lastPathSegment!!))))) else spec
        }
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(source))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        session = MediaLibrarySession.Builder(this, player, Rappels())
            .setSessionActivity(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setMediaButtonPreferences(boutons)
            .build()
    }

    override fun onGetSession(c: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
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

    private val boutons = listOf(
        bouton(ARCHIVER, "Archiver", R.drawable.ic_archive),
        bouton(CORBEILLE, "Corbeille", R.drawable.ic_trash),
        bouton(COMPLET, "Mail complet", R.drawable.ic_full),
    )

    private fun bouton(action: String, nom: String, icone: Int) = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
        .setCustomIconResId(icone).setDisplayName(nom).setSessionCommand(SessionCommand(action, Bundle.EMPTY))
        .setSlots(CommandButton.SLOT_OVERFLOW).build()

    // --- Éléments affichés dans la voiture ---

    private fun image(res: String) = Uri.parse("android.resource://$packageName/drawable/$res")

    private fun dossier(id: String, titre: String) = MediaItem.Builder().setMediaId(id).setMediaMetadata(
        MediaMetadata.Builder().setTitle(titre).setIsBrowsable(true).setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).setArtworkUri(image("ic_mail")).build()).build()

    private fun piste(p: Piste, titre: String, sousTitre: String, album: String) = MediaItem.Builder()
        .setMediaId(p.code()).setUri(Uri.Builder().scheme("mail").authority("lecture").appendPath(p.code()).build())
        .setMediaMetadata(MediaMetadata.Builder().setTitle(titre).setArtist(sousTitre).setAlbumTitle(album)
            .setIsBrowsable(false).setIsPlayable(true).setArtworkUri(image("cover")).build()).build()

    private fun info(m: String) = piste(Piste.Info(m), m, "Mails auto", "")

    private fun pistes(b: Boite, ageMax: Long = 30_000): List<MediaItem> = try {
        tournee.mails(b.email, ageMax).map { piste(Piste.UnMail(b.email, it.id, false), it.subject, it.from, b.libelle) }
            .ifEmpty { listOf(info("Aucun mail non lu dans ${b.libelle}.")) }
    } catch (e: IOException) { listOf(info(message(e))) }

    private fun choisit(id: String, recherche: String?): MediaSession.MediaItemsWithStartPosition {
        val boites = reglages.boites
        val p = runCatching { Piste.lis(id) }.getOrNull()
        if (p is Piste.Info) return depuis(listOf(info(p.message)), 0)
        val email = (p as? Piste.UnMail)?.email ?: id.removePrefix(BOITE)
        val b = boites.find { it.email == email }
            ?: recherche?.takeIf { it.isNotBlank() }?.let { r -> boites.find { r.contains(it.libelle, true) } }
            ?: boites.find { it.email == reglages.derniere } ?: boites.firstOrNull()
            ?: return depuis(listOf(info(SANS_BOITE)), 0)
        reglages.derniere = b.email
        // Un mail choisi dans la liste doit être retrouvé même si elle a été chargée il y a un moment.
        val l = pistes(b, if (p != null) Long.MAX_VALUE else 30_000)
        return depuis(l, l.indexOfFirst { it.mediaId == id }.coerceAtLeast(0))
    }

    private fun depuis(l: List<MediaItem>, k: Int) = MediaSession.MediaItemsWithStartPosition(l, k, C.TIME_UNSET)

    private inner class Rappels : MediaLibrarySession.Callback {
        /** Seuls Android Auto et le système ont accès aux mails, pas les autres applications. */
        override fun onConnect(s: MediaSession, c: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            if (c.packageName != packageName && !c.isTrusted && !s.isMediaNotificationController(c) && c.packageName !in AUTORISES)
                return MediaSession.ConnectionResult.reject()
            val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
            boutons.forEach { cmds.add(it.sessionCommand!!) }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(s).setAvailableSessionCommands(cmds.build()).build()
        }

        override fun onGetLibraryRoot(s: MediaLibrarySession, c: MediaSession.ControllerInfo, params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> {
            val extras = Bundle().apply {
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            }
            return Futures.immediateFuture(LibraryResult.ofItem(dossier(RACINE, "Mails auto"), LibraryParams.Builder().setExtras(extras).build()))
        }

        override fun onGetItem(s: MediaLibrarySession, c: MediaSession.ControllerInfo, id: String): ListenableFuture<LibraryResult<MediaItem>> = fond.submit(Callable {
            val b = reglages.boites.find { BOITE + it.email == id }
            when {
                id == RACINE -> LibraryResult.ofItem(dossier(RACINE, "Mails auto"), null)
                b != null -> LibraryResult.ofItem(dossier(id, b.libelle), null)
                else -> choisit(id, null).mediaItems.find { it.mediaId == id }?.let { LibraryResult.ofItem(it, null) }
                    ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            }
        })

        override fun onGetChildren(s: MediaLibrarySession, c: MediaSession.ControllerInfo, parent: String, page: Int, taille: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = fond.submit(Callable {
            val boites = reglages.boites
            val l = when {
                parent == RACINE && boites.isEmpty() -> listOf(dossier(REGLER, "À configurer"))
                parent == RACINE -> boites.map { dossier(BOITE + it.email, it.libelle) }
                parent == REGLER -> listOf(info(SANS_BOITE))
                else -> boites.find { BOITE + it.email == parent }?.let { pistes(it) } ?: return@Callable LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            }
            LibraryResult.ofItemList(l.drop((page.toLong() * taille).coerceAtMost(l.size.toLong()).toInt()).take(taille), params)
        })

        override fun onSetMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>, debut: Int, pos: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = fond.submit(Callable {
            val m = items.getOrNull(debut) ?: items.firstOrNull()
            choisit(m?.mediaId.orEmpty(), m?.requestMetadata?.searchQuery)
        })

        override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> = fond.submit(Callable {
            items.flatMap { choisit(it.mediaId, it.requestMetadata.searchQuery).mediaItems }.toMutableList()
        })

        override fun onPlaybackResumption(s: MediaSession, c: MediaSession.ControllerInfo, lecture: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
            fond.submit(Callable { choisit("", null) })

        override fun onCustomCommand(s: MediaSession, c: MediaSession.ControllerInfo, cmd: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            val p = player.currentMediaItem?.let { runCatching { Piste.lis(it.mediaId) }.getOrNull() } as? Piste.UnMail
                ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
            if (cmd.customAction == COMPLET) { litComplet(p); return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS)) }
            // Un double appui ne doit pas emporter aussi le mail suivant.
            val t = SystemClock.elapsedRealtime()
            if (derniereAction != 0L && t - derniereAction < ANTI_DOUBLE_MS) return Futures.immediateFuture(SessionResult(SessionError.INFO_CANCELLED))
            derniereAction = t
            val res = fond.submit(Callable {
                if (cmd.customAction == ARCHIVER) tournee.archive(p.email, p.id) else tournee.corbeille(p.email, p.id)
            })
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

    private fun annonce(m: String) {
        val k = player.currentMediaItemIndex + 1
        player.addMediaItem(k, info(m))
        player.seekTo(k, 0)
    }

    private fun litComplet(p: Piste.UnMail) {
        if (p.complet) { player.seekTo(0); return }
        val k = player.currentMediaItemIndex
        val md = player.currentMediaItem!!.mediaMetadata
        player.addMediaItem(k + 1, piste(p.copy(complet = true), md.title.toString(), md.artist.toString(), md.albumTitle.toString()))
        player.seekTo(k + 1, 0)
        player.removeMediaItem(k)
        player.prepare()
        player.play()
    }

    private fun retire(p: Piste.UnMail) {
        for (k in player.mediaItemCount - 1 downTo 0) {
            val q = runCatching { Piste.lis(player.getMediaItemAt(k).mediaId) }.getOrNull() as? Piste.UnMail
            if (q?.id != p.id || q.email != p.email) continue
            if (k == player.mediaItemCount - 1 && k == player.currentMediaItemIndex) player.addMediaItem(info("C’était le dernier mail."))
            player.removeMediaItem(k)
        }
    }

    companion object {
        const val RACINE = "racine"
        const val BOITE = "boite|"
        const val ARCHIVER = "app.mailvoiture.ARCHIVER"
        const val CORBEILLE = "app.mailvoiture.CORBEILLE"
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

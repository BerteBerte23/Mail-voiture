package app.mailvoiture

import android.app.Application
import android.content.ComponentName
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.ListenableFuture
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** Pilote le service comme le ferait l'écran de la voiture. */
@RunWith(RobolectricTestRunner::class)
class CarServiceTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val courrier = FauxCourrier("1", "2", "3")
    private lateinit var b: MediaBrowser
    private lateinit var service: org.robolectric.android.controller.ServiceController<CarService>

    private fun jusqua(quoi: String, f: () -> Boolean) {
        repeat(500) { shadowOf(Looper.getMainLooper()).idle(); if (f()) return; Thread.sleep(10) }
        fail("Jamais atteint : $quoi")
    }
    private fun <T> attends(f: ListenableFuture<T>): T { jusqua("réponse") { f.isDone }; return f.get() }
    private fun courant() = b.currentMediaItem?.mediaId
    private fun action(a: String) = attends(b.sendCustomCommand(SessionCommand(a, Bundle.EMPTY), Bundle.EMPTY)).resultCode
    private fun id(n: Int) = Piste.UnMail("a@x.fr", "$n", false).code()

    @Before fun debut() {
        Reglages(app).boites = listOf(Boite("a@x.fr", "Pro", false), Boite("b@x.fr", "Foot", false))
        CarService.courrier = { courrier }
        service = Robolectric.buildService(CarService::class.java).create()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, CarService::class.java),
            service.get().onBind(android.content.Intent("androidx.media3.session.MediaLibraryService")))
        b = attends(MediaBrowser.Builder(app, SessionToken(app, ComponentName(app, CarService::class.java))).buildAsync())
    }

    @After fun fin() { b.release(); service.destroy(); CarService.courrier = null }

    private fun joue(n: Int) {
        b.setMediaItem(MediaItem.Builder().setMediaId(id(n)).build())
        jusqua("liste chargée") { b.mediaItemCount == 3 && courant() == id(n) }
    }

    @Test fun boitesPuisMails() {
        val racine = attends(b.getLibraryRoot(null)).value!!
        val l = attends(b.getChildren(racine.mediaId, 0, 100, null)).value!!
        assertEquals(listOf("Pro", "Foot", "Classer"), l.map { it.mediaMetadata.title.toString() })
        val tout = attends(b.getChildren(l[0].mediaId, 0, Int.MAX_VALUE, null)).value!!
        assertEquals("Déjà lus (Pro)", tout[0].mediaMetadata.title); assertEquals(true, tout[0].mediaMetadata.isBrowsable)
        val m = tout.drop(1)
        assertEquals(listOf("Objet 1", "Objet 2", "Objet 3"), m.map { it.mediaMetadata.title.toString() })
        assertTrue(m.all { it.mediaMetadata.isPlayable == true })
        assertEquals(0, attends(b.getChildren(l[0].mediaId, 1, 100, null)).value!!.size)
    }

    @Test fun choisirUnMailChargeTouteLaBoite() { joue(2); b.seekToNextMediaItem(); jusqua("suivant") { courant() == id(3) } }

    @Test fun archiverPasseAuSuivantEtDoubleAppuiIgnore() {
        joue(1)
        assertEquals(SessionResult.RESULT_SUCCESS, action(CarService.ARCHIVER))
        assertEquals(androidx.media3.session.SessionError.INFO_CANCELLED, action(CarService.ARCHIVER))
        jusqua("mail 2") { courant() == id(2) }
        assertEquals(listOf("archive a@x.fr 1"), courrier.actions.toList())
        SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + 5000); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertEquals(SessionResult.RESULT_SUCCESS, action(CarService.CORBEILLE))
        jusqua("mail 3") { courant() == id(3) }
        assertEquals(listOf("archive a@x.fr 1", "corbeille 2"), courrier.actions.toList())
    }

    @Test fun dernierMailAnnonce() { joue(3); action(CarService.ARCHIVER); jusqua("annonce") { courant()!!.startsWith("info|C’était le dernier") } }

    @Test fun panneGardeLeMail() {
        joue(1); courrier.panne = true
        assertTrue(action(CarService.ARCHIVER) < 0)
        jusqua("annonce") { courant()!!.startsWith("info|Action impossible") }
        assertEquals(id(1), b.getMediaItemAt(0).mediaId)
    }

    private fun tuiles() = attends(b.getChildren(CarService.CLASSER, 0, 100, null)).value!!
    private fun touche(titre: String) = b.setMediaItem(MediaItem.Builder().setMediaId(tuiles().first { it.mediaMetadata.title == titre }.mediaId).build())

    @Test fun dejaLusEcouteEtArchive() {
        val dossier = BOITE_LUS
        val l = attends(b.getChildren(dossier, 0, 100, null)).value!!
        assertEquals(listOf("Vieux 7", "Vieux 8"), l.map { it.mediaMetadata.title.toString() })
        b.setMediaItem(MediaItem.Builder().setMediaId(l[0].mediaId).build())
        jusqua("mail 7") { b.mediaItemCount == 2 && courant() == l[0].mediaId }
        assertEquals("Vieux 7", tuiles()[0].mediaMetadata.artist)
        action(CarService.ARCHIVER); jusqua("mail 8") { courant() == l[1].mediaId }
        assertEquals(listOf("archive a@x.fr 7"), courrier.actions.toList())
        assertEquals(1, attends(b.getChildren(dossier, 0, 100, null)).value!!.size)
        assertEquals("Déjà lus (Pro)", attends(b.getItem(dossier)).value!!.mediaMetadata.title)
    }

    private val BOITE_LUS = CarService.BOITE + Tournee.dejaLus("a@x.fr")

    @Test fun grandesTuiles() {
        assertTrue(tuiles().single().mediaId.startsWith("info|"))
        joue(2)
        assertEquals(listOf("Archiver", "Corbeille", "Laisser", "Clients", "Factures"), tuiles().map { it.mediaMetadata.title.toString() })
        assertTrue(tuiles().all { it.mediaMetadata.artist == "Objet 2" })
    }

    @Test fun rangerDansUnDossierPuisSuivant() {
        joue(1); touche("Factures")
        jusqua("mail 2") { courant() == id(2) }
        assertEquals(listOf("L2 1"), courrier.actions.toList()); assertEquals(2, b.mediaItemCount)
    }

    @Test fun tuileLaisserGardeLeMail() {
        joue(1); touche("Laisser"); jusqua("mail 2") { courant() == id(2) }
        assertTrue(courrier.actions.isEmpty()); assertEquals(id(1), b.getMediaItemAt(0).mediaId)
    }

    @Test fun tuileEnPanneGardeLeMail() {
        joue(1); courrier.panne = true; touche("Clients")
        jusqua("annonce") { courant()!!.startsWith("info|Action impossible") }; assertEquals(id(1), b.getMediaItemAt(1).mediaId)
    }

    @Test fun boutonLaisser() {
        joue(2); action(CarService.LAISSER); jusqua("mail 3") { courant() == id(3) }
        action(CarService.LAISSER); jusqua("fin") { courant()!!.startsWith("info|C’était") }; assertTrue(courrier.actions.isEmpty())
    }

    @Test fun boutonDossierAttendLeChoix() {
        joue(1); action(CarService.DOSSIER)
        jusqua("consigne") { b.mediaMetadata.title.toString().contains("Classer") }
        assertFalse(b.playWhenReady); assertEquals("Objet 1", b.mediaMetadata.artist)
        touche("Clients"); jusqua("mail 2") { courant() == id(2) }
        assertEquals("Objet 2", b.mediaMetadata.title); assertEquals(listOf("L1 1"), courrier.actions.toList())
    }

    @Test fun mailComplet() { joue(1); action(CarService.COMPLET); jusqua("complet") { courant() == "mail|a@x.fr|1|1" }; assertEquals(3, b.mediaItemCount) }

    @Test fun commandeVocale() {
        b.setMediaItem(MediaItem.Builder().setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery("mes mails foot").build()).build())
        jusqua("boîte Foot") { courant() == "mail|b@x.fr|1|0" }
    }
}

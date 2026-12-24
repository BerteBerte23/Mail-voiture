package app.mailvoiture

import android.content.ComponentName
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/** Lecture réelle, avec la voix par défaut du téléphone et de faux mails. Sans voix installée : choisir FausseVoix. */
@RunWith(AndroidJUnit4::class)
class LectureTest {
    private val ins = InstrumentationRegistry.getInstrumentation()

    private fun lisTitre(b: MediaBrowser, k: Int) = b.getMediaItemAt(k).mediaMetadata.title.toString()

    @Test fun lesMailsSontLusLUnApresLAutre() {
        val ctx = ins.targetContext
        val r = Reglages(ctx)
        val avant = r.boites
        val attente = r.attente
        r.attente = 5
        r.boites = listOf(Boite("a@x.fr", "Pro", false))
        CarService.courrier = { object : Courrier {
            override fun mails(email: String, lus: Boolean) = listOf("1", "2").map { Mail(it, "Objet $it", "Objet $it", false, "Paul", "Bonjour, ceci est le mail $it.") }
            override fun archive(email: String, id: String) {}
            override fun corbeille(email: String, id: String) {}
            override fun dossiers(email: String) = emptyList<Dossier>()
            override fun range(email: String, id: String, dossier: String) {}
        } }
        val b = MediaBrowser.Builder(ctx, SessionToken(ctx, ComponentName(ctx, CarService::class.java)))
            .setApplicationLooper(ctx.mainLooper).buildAsync().get(60, TimeUnit.SECONDS)
        fun <T> lis(f: () -> T): T { var v: T? = null; ins.runOnMainSync { v = f() }; @Suppress("UNCHECKED_CAST") return v as T }
        fun jusqua(quoi: String, f: () -> Boolean) {
            val fin = System.currentTimeMillis() + 180_000
            while (System.currentTimeMillis() < fin) { if (lis(f)) return; Thread.sleep(200) }
            fail("$quoi ; état ${lis { "${b.playbackState} ${b.playerError?.cause} ${b.currentMediaItem?.mediaId} ${b.currentPosition}" }}")
        }
        try {
            lis { b.setMediaItem(MediaItem.Builder().setMediaId("mail|a@x.fr|1|0").build()); b.prepare(); b.play() }
            jusqua("le mail 1 est lu") { b.isPlaying && b.currentPosition > 500 }
            assertTrue(lis { b.duration } > 1500)
            jusqua("temps de décision") { b.mediaMetadata.title.toString().startsWith("Archiver") && b.mediaMetadata.artist == "Objet 1" }
            assertTrue("la lecture continue", lis { b.isPlaying && b.currentMediaItem?.mediaId == "mail|a@x.fr|1|0" })
            assertTrue(lis { b.mediaButtonPreferences.any { it.sessionCommand?.customAction == CarService.LAISSER } })
            val t = System.currentTimeMillis()
            jusqua("le mail 2 suit tout seul") { b.isPlaying && b.currentMediaItem?.mediaId == "mail|a@x.fr|2|0" }
            assertTrue("environ 5 secondes d’attente", System.currentTimeMillis() - t > 3000)
            jusqua("titre normal") { b.mediaMetadata.title == "Objet 2" && lisTitre(b, 0) == "Objet 1" }
        } finally { lis { b.release() }; r.boites = avant; r.attente = attente; CarService.courrier = null }
    }
}

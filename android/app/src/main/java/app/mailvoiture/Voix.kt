package app.mailvoiture

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/** Transforme un texte en fichier audio avec la voix du téléphone. */
class Voix(ctx: Context, private val reglages: Reglages, nomDossier: String) {
    private val dossier = File(ctx.cacheDir, nomDossier).apply { mkdirs() }
    private val pret = CountDownLatch(1)
    @Volatile private var etat = TextToSpeech.ERROR
    private val tts = TextToSpeech(ctx.applicationContext) { etat = it; pret.countDown() }
    private val verrou = ReentrantLock()

    init { vide() }

    /** Les fichiers contiennent le texte des mails : on ne les garde pas. */
    private fun vide() { dossier.listFiles()?.forEach { it.delete() } }

    fun ferme() { tts.shutdown(); vide() }

    fun voixFrancaises(): List<Voice> {
        if (!pret.await(10, TimeUnit.SECONDS) || etat != TextToSpeech.SUCCESS) return emptyList()
        return runCatching { tts.voices }.getOrNull().orEmpty().filterNotNull()
            .filter { it.locale.language == "fr" && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
            .sortedWith(compareBy({ it.locale.country != "FR" }, { it.isNetworkConnectionRequired }, { it.name }))
    }

    /** [silence] : secondes ajoutées à la fin. */
    fun fichier(texte: String, silence: Int = 0): File {
        val cle = MessageDigest.getInstance("SHA-256").digest("${reglages.voix}|${reglages.vitesse}|$silence|$texte".toByteArray())
            .joinToString("") { "%02x".format(it) }
        val f = File(dossier, "$cle.wav")
        if (f.exists()) return f
        try {
            verrou.lockInterruptibly()
            try {
                if (f.exists()) return f
                if (!pret.await(15, TimeUnit.SECONDS) || etat != TextToSpeech.SUCCESS) throw IOException("Synthèse vocale indisponible sur ce téléphone")
                regle()
                val parts = Texte.morceaux(texte, 1000).mapIndexed { k, t -> File(dossier, "$cle.$k.part").also { synthetise(t, it) } }
                val tmp = File(dossier, "$cle.tmp")
                Wav.assemble(parts, tmp, silence)
                parts.forEach { it.delete() }
                if (!tmp.renameTo(f)) throw IOException("Écriture audio impossible")
                return f
            } finally { verrou.unlock() }
        } catch (e: InterruptedException) { throw InterruptedIOException().apply { initCause(e) } }
    }

    private fun regle() {
        tts.setLanguage(Locale.FRANCE)
        reglages.voix.takeIf { it.isNotEmpty() }?.let { n -> runCatching { tts.voices }.getOrNull()?.find { it?.name == n }?.let { tts.setVoice(it) } }
        tts.setSpeechRate(reglages.vitesse)
    }

    private fun synthetise(t: String, f: File) {
        val fini = CountDownLatch(1)
        var ok = false
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { if (id == f.name) { ok = true; fini.countDown() } }
            @Deprecated("Ancienne version") override fun onError(id: String?) { if (id == f.name) fini.countDown() }
            override fun onError(id: String?, code: Int) { if (id == f.name) fini.countDown() }
        })
        if (tts.synthesizeToFile(t, Bundle(), f, f.name) != TextToSpeech.SUCCESS) throw IOException("La voix n’a pas démarré")
        try {
            if (!fini.await(90, TimeUnit.SECONDS)) { tts.stop(); throw IOException("La voix ne répond pas") }
        } catch (e: InterruptedException) { tts.stop(); throw e }
        if (!ok) throw IOException("Erreur de synthèse vocale")
    }
}

object Wav {
    private class Son(val fmt: ByteArray, val debut: Long, val taille: Long)

    private fun lis(f: File): Son = java.io.RandomAccessFile(f, "r").use { r ->
        if (r.length() < 12) throw IOException("Audio vide")
        r.seek(12)
        var fmt: ByteArray? = null
        val h = ByteArray(8)
        while (r.filePointer + 8 <= r.length()) {
            r.readFully(h)
            val nom = String(h, 0, 4, Charsets.US_ASCII)
            val n = ByteBuffer.wrap(h, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
            val reste = r.length() - r.filePointer
            if (nom == "data") return Son(fmt ?: throw IOException("Audio illisible"), r.filePointer, minOf(n, reste))
            if (n > reste) break
            if (nom == "fmt ") fmt = ByteArray(n.toInt()).also { r.readFully(it) } else r.seek(r.filePointer + n)
            if (n % 2 == 1L) r.seek(r.filePointer + 1)
        }
        throw IOException("Audio illisible")
    }

    /** Met bout à bout des fichiers WAV de même format. */
    fun assemble(parts: List<File>, sortie: File, silence: Int = 0) {
        val sons = parts.map { lis(it) }
        if (sons.isEmpty() || sons.any { !it.fmt.contentEquals(sons[0].fmt) }) throw IOException("Formats audio différents")
        val fmt = sons[0].fmt
        val f = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
        val bloc = f.getShort(12).coerceAtLeast(1)
        val vide = f.getInt(8) * silence / bloc * bloc
        val total = sons.sumOf { it.taille }.toInt() + vide
        val h = ByteBuffer.allocate(28 + fmt.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(20 + fmt.size + total).put("WAVEfmt ".toByteArray()).putInt(fmt.size).put(fmt)
            .put("data".toByteArray()).putInt(total)
        sortie.outputStream().use { o ->
            o.write(h.array())
            parts.zip(sons).forEach { (f, s) ->
                f.inputStream().use { i ->
                    i.channel.position(s.debut)
                    val b = ByteArray(64 * 1024)
                    var reste = s.taille
                    while (reste > 0) {
                        val n = i.read(b, 0, minOf(b.size.toLong(), reste).toInt())
                        if (n < 0) break
                        o.write(b, 0, n); reste -= n
                    }
                }
            }
            // En 8 bits, le silence vaut 128 et non 0.
            o.write(ByteArray(vide) { if (f.getShort(14).toInt() == 8) 128.toByte() else 0 })
        }
    }
}

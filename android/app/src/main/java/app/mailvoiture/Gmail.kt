package app.mailvoiture

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class ErreurHttp(val code: Int, message: String) : IOException(message)
class ConnexionRequise : IOException("Connexion Google requise")

object Http {
    fun json(methode: String, url: String, entetes: Map<String, String>, corps: JSONObject? = null, delaiMs: Int = 20_000): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = methode
            c.connectTimeout = 10_000
            c.readTimeout = delaiMs
            entetes.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (corps != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(corps.toString().toByteArray()) }
            } else if (methode == "POST") {
                c.doOutput = true
                c.setFixedLengthStreamingMode(0)
                c.outputStream.close()
            }
            val code = c.responseCode
            val txt = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            if (code >= 400) throw ErreurHttp(code, runCatching { JSONObject(txt).getJSONObject("error").getString("message") }.getOrDefault("Erreur $code"))
            return if (txt.isBlank()) JSONObject() else JSONObject(txt)
        } finally { c.disconnect() }
    }
}

/** Accès Gmail. Appels bloquants : jamais depuis le fil principal. */
interface Courrier {
    /** Boîte de réception, non lus ou déjà lus, les plus récents d'abord. */
    fun mails(email: String, lus: Boolean): List<Mail>
    fun archive(email: String, id: String)
    fun corbeille(email: String, id: String)
    fun dossiers(email: String): List<Dossier>
    fun range(email: String, id: String, dossier: String)
}

data class Dossier(val id: String, val nom: String)

class Gmail(ctx: Context) : Courrier {
    private val client = Identity.getAuthorizationClient(ctx.applicationContext)

    /** Google Play Services renouvelle le jeton tout seul tant que l'accès est accordé. */
    private fun jeton(email: String): String {
        val r = attends(client.authorize(demande(email)))
        if (r.hasResolution()) throw ConnexionRequise()
        return r.accessToken ?: throw ConnexionRequise()
    }

    private fun <T> attends(t: com.google.android.gms.tasks.Task<T>): T = try {
        Tasks.await(t, 20, TimeUnit.SECONDS)
    } catch (e: ExecutionException) { throw IOException(e.cause?.message, e.cause) } catch (e: TimeoutException) { throw IOException("Google ne répond pas", e) }

    private fun api(email: String, chemin: String, methode: String = "GET", corps: JSONObject? = null): JSONObject {
        fun appel(j: String) = Http.json(methode, "https://gmail.googleapis.com/gmail/v1/users/me/$chemin", mapOf("Authorization" to "Bearer $j"), corps)
        val j = jeton(email)
        return try { appel(j) } catch (e: ErreurHttp) {
            if (e.code != 401) throw e
            attends(client.clearToken(ClearTokenRequest.builder().setToken(j).build()))
            appel(jeton(email))
        }
    }

    fun adresse(email: String): String = api(email, "profile").getString("emailAddress")

    override fun mails(email: String, lus: Boolean): List<Mail> {
        val ids = api(email, "messages?q=in%3Ainbox%20is%3A${if (lus) "read" else "unread"}&maxResults=${if (lus) 25 else 15}").optJSONArray("messages") ?: return emptyList()
        return (0 until ids.length()).toList().parallelStream()
            .map { Texte.lisMail(api(email, "messages/" + ids.getJSONObject(it).getString("id") + "?format=full")) }
            .toArray().map { it as Mail }
    }

    override fun archive(email: String, id: String) {
        api(email, "messages/$id/modify", "POST", JSONObject().put("removeLabelIds", JSONArray(listOf("INBOX", "UNREAD"))))
    }

    override fun corbeille(email: String, id: String) { api(email, "messages/$id/trash", "POST") }

    override fun dossiers(email: String): List<Dossier> {
        val a = api(email, "labels").optJSONArray("labels") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("type") == "user" }
            .map { Dossier(it.getString("id"), it.getString("name")) }.sortedBy { it.nom.lowercase() }
    }

    override fun range(email: String, id: String, dossier: String) {
        api(email, "messages/$id/modify", "POST", JSONObject()
            .put("addLabelIds", JSONArray(listOf(dossier))).put("removeLabelIds", JSONArray(listOf("INBOX", "UNREAD"))))
    }

    companion object {
        fun demande(email: String): AuthorizationRequest = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/gmail.modify")))
            .setAccount(Account(email, "com.google"))
            .build()
    }
}

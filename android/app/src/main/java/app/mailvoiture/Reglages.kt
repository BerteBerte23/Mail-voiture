package app.mailvoiture

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Boite(val email: String, val nom: String, val ia: Boolean) {
    val libelle get() = nom.ifBlank { email.substringBefore('@') }
}

/** Réglages gardés uniquement sur le téléphone. */
class Reglages(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("mv", Context.MODE_PRIVATE)

    var boites: List<Boite>
        get() = JSONArray(p.getString("boites", "[]")).let { a ->
            (0 until a.length()).map { a.getJSONObject(it).run { Boite(getString("email"), optString("nom"), optBoolean("ia")) } }
        }
        set(v) = p.edit().putString("boites", JSONArray(v.map {
            JSONObject().put("email", it.email).put("nom", it.nom).put("ia", it.ia)
        }).toString()).apply()

    private fun txt(k: String, d: String = "") = p.getString(k, d) ?: d
    private fun met(k: String, v: String) = p.edit().putString(k, v).apply()

    var cleGemini get() = txt("gk"); set(v) = met("gk", v)
    var prenom get() = txt("fn"); set(v) = met("fn", v)
    var voix get() = txt("voix"); set(v) = met("voix", v)
    var vitesse get() = p.getFloat("vitesse", 1f); set(v) = p.edit().putFloat("vitesse", v).apply()
    /** Secondes laissées après chaque mail pour choisir quoi en faire. */
    var attente get() = p.getInt("attente", 10); set(v) = p.edit().putInt("attente", v).apply()

    /** Derniers dossiers utilisés, le plus récent en tête. */
    var recents: List<String>
        get() = txt("recents").split(',').filter { it.isNotEmpty() }
        set(v) = met("recents", v.distinct().take(20).joinToString(","))
    var derniere get() = txt("derniere"); set(v) = met("derniere", v)
}

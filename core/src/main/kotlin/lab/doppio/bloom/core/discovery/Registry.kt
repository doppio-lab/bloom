package lab.doppio.bloom.core.discovery

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import lab.doppio.bloom.core.location.Location
import lab.doppio.bloom.core.location.Locations

data class Officer(val fullName: String, val role: String)

object Registry {
    /** People who run the company. Board members, supervisory boards and auditors are listed too, and are left out. */
    private val executive = Regex("(?i)pr[ée]sident|directeur g[ée]n[ée]ral|g[ée]rant|dirigeant")
    private val notExecutive = Regex("(?i)commissaire|conseil de surveillance")

    /**
     * Natural persons who run the company, from a record of the company registry. The date of birth the
     * registry publishes is not kept: it is not needed to write to someone.
     */
    fun officers(company: JsonObject): List<Officer> = (company["dirigeants"] as? JsonArray).orEmpty().mapNotNull { it.obj() }.mapNotNull { d ->
        if (d["type_dirigeant"].text() != "personne physique") return@mapNotNull null
        val role = d["qualite"].text()?.takeIf { executive.containsMatchIn(it) && !notExecutive.containsMatchIn(it) } ?: return@mapNotNull null
        val first = d["prenoms"].text()?.split(' ', ',')?.firstOrNull { it.isNotBlank() } ?: return@mapNotNull null
        // "SOUAL (DELEVALLEE)": the name in brackets is a birth name, the first one is the name in use
        val last = d["nom"].text()?.substringBefore('(')?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        Officer("${capitalise(first)} ${capitalise(last)}", role)
    }.distinct()

    /**
     * Where the company's head office is, from the `siege` of a registry record: the postal code and the
     * town ("75008 PARIS 8"). The registry gives the town in capitals and the arrondissement as a number.
     */
    fun headquarters(company: JsonObject): Location? {
        val siege = company["siege"].obj() ?: return null
        val town = listOfNotNull(siege["code_postal"].text(), siege["libelle_commune"].text()).joinToString(" ")
        return Locations.parse(town.ifEmpty { null })
    }

    /** The registry writes names in capitals: "JEAN-PIERRE" becomes "Jean-Pierre". */
    private fun capitalise(name: String): String =
        name.lowercase().split(' ').joinToString(" ") { word -> word.split('-').joinToString("-") { it.replaceFirstChar(Char::uppercase) } }
}

package lab.doppio.bloom.core.location

/** How the work is done, when a posting or a request says so. */
enum class WorkMode { ON_SITE, HYBRID, REMOTE }

/**
 * One place, as precisely as the source states it. Every field is optional: a source that says "Lyon (69)"
 * gives a city and a department, one that says "Remote - France" gives only a country.
 */
data class Place(
    val city: String? = null,
    val postalCode: String? = null,
    /** "01" to "95" (Corsica is "2A" or "2B"), "971" and above for the overseas departments and collectivities. */
    val department: String? = null,
    val region: String? = null,
    /** ISO 3166-1 alpha-2 code, null when nothing in the text says where the place is. */
    val country: String? = null,
    /** Paris, Lyon and Marseille only. */
    val arrondissement: Int? = null,
) {
    val inFrance: Boolean get() = country == Locations.FRANCE
}

/** What a free-text location says: the places it names, and the work mode if it states one. */
data class Location(val raw: String, val places: List<Place>, val workMode: WorkMode?) {
    /**
     * True when at least one place is in France, false when every place is known to be elsewhere,
     * null when the text does not say (no place, or a place the parser does not know).
     */
    val inFrance: Boolean?
        get() = when {
            places.any { it.inFrance } -> true
            places.isNotEmpty() && places.all { it.country != null } -> false
            else -> null
        }
}

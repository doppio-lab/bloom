package lab.doppio.bloom.core.location

/**
 * Reads the free-text places that sources give ("75008 Paris", "Lyon (69)", "Remote - France", "Paris, Paris, France",
 * "75 - PARIS 08") into a [Location]. Pure: no I/O, and nothing is guessed beyond the tables of [Geography].
 *
 * What the parser decides, and what it leaves open:
 *  - a place is in France when the text says so (country, city, department, region or a French postal code)
 *    and nothing says otherwise; an explicit country or a known foreign city always wins over a postal code
 *    ("10115 Berlin" is German although 10 is the Aube);
 *  - a name the tables do not know is kept as a city with no country: the answer is "unknown", never "France";
 *  - a list ("Paris or Berlin", "Paris / Lyon", "Paris, Berlin") gives one place per item.
 */
object Locations {
    const val FRANCE = "FR"

    private val POSTAL = Regex("(?<!\\d)(\\d{5})(?!\\d)")
    private val CEDEX = Regex("(?i)\\bcedex\\b\\s*\\d*")
    private val DEPARTMENT_IN_BRACKETS = Regex("(?i)\\(\\s*(\\d{2,3}|2[ab])\\s*\\)")
    private val DEPARTMENT_PREFIX = Regex("(?i)^\\s*(\\d{2,3}|2[ab])\\s+[-–]\\s+(?=\\S)")
    private val DEPARTMENT_SUFFIX = Regex("(?i)\\(\\s*(\\d{2,3}|2[ab])\\s*\\)\\s*$")
    private val ALTERNATIVES = Regex("\\s*[;|/\\n•]\\s*|\\s+(?:or|ou|and)\\s+|\\s+&\\s+", RegexOption.IGNORE_CASE)
    private val TOKENS = Regex("[,:]|\\s+[-–\u2014]\\s+")
    private val ARRONDISSEMENT = Regex("^(paris|lyon|marseille)\\s+(\\d{1,2})\\s*(?:e|er|eme|ieme|th|nd|rd|st)?(?:\\s+arrondissement)?$")
    private val AREA_WORDS = Regex("^(?:greater|metropolitan|grand)\\s+|\\s+(?:metropolitan area|area|region|metropole|et sa region|et environs)$")
    private val UPPER_CODE = Regex("^[A-Z]{2,3}$")
    private val MAX_ARRONDISSEMENT = mapOf("paris" to 20, "lyon" to 9, "marseille" to 16)

    private val WORK_PHRASE = Regex(
        "(?iu)(?:partial(?:ly)?\\s+|full(?:y)?[\\s-]+|100\\s*%\\s*)?" +
            "(?:remote(?:ly)?|t[eé]l[eé]travail|telework(?:ing)?|home[\\s-]?office|work(?:ing)?\\s+from\\s+home|wfh|hybrid[e]?|distanciel|" +
            "on[\\s-]?site|sur\\s+site|pr[eé]sentiel|[aà]\\s+distance|worldwide|anywhere)" +
            "(?:[\\s-]+(?:partiel|partial|total|complet|friendly|first|possible|ok|only|eligible))?",
    )
    private val HYBRID = Regex("(?iu)hybrid|partiel|partial")
    private val REMOTE = Regex("(?iu)remote|t[eé]l[eé]travail|telework|home[\\s-]?office|from\\s+home|wfh|distanciel|[aà]\\s+distance|worldwide|anywhere")
    private val ON_SITE = Regex("(?iu)on[\\s-]?site|sur\\s+site|pr[eé]sentiel")

    /** Department of a postal code, null when it does not belong to France. Corsica is split at 20200. */
    fun departmentOfPostalCode(postalCode: String): String? {
        if (postalCode.length != 5 || !postalCode.all(Char::isDigit)) return null
        val code = when {
            postalCode.startsWith("97") || postalCode.startsWith("98") -> postalCode.take(3)
            postalCode.startsWith("20") -> if (postalCode.take(3).toInt() <= 201) "2A" else if (postalCode.take(3).toInt() <= 206) "2B" else return null
            else -> postalCode.take(2)
        }
        return code.takeIf { it in Geography.departmentByCode }
    }

    /** The department written in brackets at the end of a name: "Communauté de Communes de la Vallée de l'Ubaye Serre Ponçon (04)". */
    fun trailingDepartment(text: String?): String? =
        text?.let { DEPARTMENT_SUFFIX.find(it)?.groupValues?.get(1)?.uppercase() }?.takeIf { it in Geography.departmentByCode }

    /**
     * @param postalCode a postal code the source gives apart from the text (France Travail does), merged into the text.
     * @return null for a missing or blank text.
     */
    fun parse(raw: String?, postalCode: String? = null): Location? {
        val original = raw?.trim().orEmpty()
        if (original.isEmpty()) return null
        var text = original
        if (postalCode != null) text = "$text, ${postalCode.trim()}"
        val lower = text.lowercase()
        val workMode = when {
            HYBRID.containsMatchIn(lower) && WORK_PHRASE.containsMatchIn(lower) -> WorkMode.HYBRID
            REMOTE.containsMatchIn(lower) -> WorkMode.REMOTE
            ON_SITE.containsMatchIn(lower) -> WorkMode.ON_SITE
            else -> null
        }
        text = WORK_PHRASE.replace(text, ",")
        text = DEPARTMENT_PREFIX.replace(text) { ",#${it.groupValues[1]}," }
        text = DEPARTMENT_IN_BRACKETS.replace(text) { ",#${it.groupValues[1]}," }
        text = text.replace('(', ',').replace(')', ',')
        val places = ALTERNATIVES.split(text).flatMap { places(it) }
        return Location(original, places, workMode)
    }

    private fun places(alternative: String): List<Place> {
        val places = mutableListOf<Place>()
        var current = Builder()
        for (token in TOKENS.split(alternative).map(String::trim).filter { it.any(Char::isLetterOrDigit) }) {
            for (facets in facetGroups(token)) {
                if (facets.isEmpty()) continue
                if (current.conflictsWith(facets)) {
                    current.build()?.let(places::add)
                    current = Builder()
                }
                facets.forEach(current::add)
            }
        }
        current.build()?.let(places::add)
        return places
    }

    private sealed interface Facet {
        data class Postal(val code: String) : Facet
        data class City(val name: String, val key: String, val department: String?, val country: String?, val arrondissement: Int?, val known: Boolean) : Facet
        data class Dept(val code: String) : Facet
        data class Region(val name: String) : Facet
        data class Country(val code: String) : Facet
    }

    /** The facets of a token, one group per place it names (only "Paris et Lyon" names two). */
    private fun facetGroups(token: String): List<List<Facet>> {
        if (token.startsWith("#")) return listOf(listOfNotNull(token.drop(1).uppercase().takeIf { it in Geography.departmentByCode }?.let(Facet::Dept)))
        val out = mutableListOf<Facet>()
        var rest = token
        POSTAL.find(rest)?.let { out += Facet.Postal(it.groupValues[1]); rest = rest.replaceFirst(it.value, " ") }
        rest = CEDEX.replace(rest, " ").trim()
        if (rest.none(Char::isLetter)) return listOf(out)
        if (UPPER_CODE.matches(rest) && rest in Geography.countryByCode) return listOf(out + Facet.Country(Geography.countryByCode.getValue(rest)))
        val k = key(rest)
        if (k.isEmpty() || k in Geography.ignored) return listOf(out)
        resolve(k, rest)?.let { return listOf(out + it) }
        splitOnEt(k, rest)?.let { parts -> return parts.mapIndexed { i, part -> if (i == 0) out + part else part } }
        return listOf(out + unknown(k, rest))
    }

    /** A name the tables know, as one facet. Null when they do not. */
    private fun resolve(k: String, display: String): List<Facet>? {
        lookup(k, display)?.let { return listOf(it) }
        val unwrapped = AREA_WORDS.replace(k, "").trim()
        return if (unwrapped != k && unwrapped.isNotEmpty()) lookup(unwrapped, display)?.let { listOf(it) } else null
    }

    private fun lookup(k: String, display: String): Facet? {
        Geography.countryByKey[k]?.let { return Facet.Country(it) }
        Geography.regionByKey[k]?.let { name ->
            // An overseas region is also a department
            return Facet.Region(name)
        }
        Geography.departmentByKey[k]?.let { return Facet.Dept(it.code) }
        ARRONDISSEMENT.matchEntire(k)?.let { m ->
            val city = m.groupValues[1]
            val number = m.groupValues[2].toInt()
            if (number in 1..MAX_ARRONDISSEMENT.getValue(city)) return frenchCity(city, number)
        }
        Geography.frenchCities[k]?.let { return frenchCity(k, null) }
        Geography.foreignCities[k]?.let { return Facet.City(tidy(display), k, null, it.country, null, true) }
        return null
    }

    private fun frenchCity(k: String, arrondissement: Int?): Facet.City {
        val city = Geography.frenchCities.getValue(k)
        return Facet.City(city.name, k, city.department, Locations.FRANCE, arrondissement, true)
    }

    /** "Paris et Lyon": tried only when the whole text is unknown, because "Seine et Marne" is one name. */
    private fun splitOnEt(k: String, display: String): List<List<Facet>>? {
        if (" et " !in k) return null
        val resolved = k.split(" et ").map { resolve(it, display) }
        return if (resolved.all { it != null }) resolved.map { it!! } else null
    }

    private fun unknown(k: String, display: String): List<Facet> {
        if (display.any(Char::isDigit) || k.length <= 3 || k.split(' ').size > 5 || display.length > 40) return emptyList()
        return listOf(Facet.City(tidy(display), k, null, null, null, false))
    }

    /** A name as written, except that "BERLIN" becomes "Berlin". */
    private fun tidy(display: String): String =
        if (display == display.uppercase()) display.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar(Char::uppercase) } else display

    private class Builder {
        private var city: Facet.City? = null
        private var postal: String? = null
        private var dept: String? = null
        private var region: String? = null
        private var country: String? = null

        private fun isEmpty() = city == null && postal == null && dept == null && region == null && country == null

        fun conflictsWith(facets: List<Facet>): Boolean = !isEmpty() && facets.any { f ->
            when (f) {
                is Facet.Postal -> postal != null && postal != f.code
                // A name the tables do not know after a known one is read as its subdivision ("Paris, Texas"), not as a second place
                is Facet.City -> city != null && f.known && city?.key != f.key
                is Facet.Dept -> dept != null && dept != f.code
                is Facet.Region -> region != null && region != f.name
                is Facet.Country -> country != null && country != f.code
            }
        }

        fun add(f: Facet) {
            when (f) {
                is Facet.Postal -> postal = f.code
                is Facet.City -> if (city == null || f.known) city = f
                is Facet.Dept -> dept = f.code
                is Facet.Region -> region = f.name
                is Facet.Country -> country = f.code
            }
        }

        fun build(): Place? {
            if (isEmpty()) return null
            val postalDept = postal?.let(::departmentOfPostalCode)
            // Monaco shares the 98 prefix of the overseas collectivities
            val monaco = postal?.startsWith("980") == true
            val stated = country ?: city?.country?.takeIf { it != FRANCE } ?: if (monaco) "MC" else null
            val frenchSignal = city?.country == FRANCE || city?.department != null || dept != null || region != null || postalDept != null
            val inFrance = if (stated != null) stated == FRANCE else frenchSignal
            val resolvedCountry = stated ?: if (inFrance) FRANCE else null
            val department = if (inFrance) dept ?: postalDept ?: city?.department else null
            val resolvedRegion = region ?: department?.let { Geography.departmentByCode[it]?.region }.takeIf { inFrance }
            val arrondissement = city?.arrondissement ?: arrondissementOf(city, postal)
            return Place(
                city = city?.name,
                postalCode = postal,
                department = department,
                region = resolvedRegion,
                country = resolvedCountry,
                arrondissement = arrondissement,
            )
        }

        private fun arrondissementOf(city: Facet.City?, postal: String?): Int? {
            if (city == null || postal == null) return null
            val number = postal.takeLast(2).toIntOrNull() ?: return null
            return when (city.key) {
                "paris" -> if (postal.startsWith("750") && number in 1..20) number else if (postal == "75116") 16 else null
                "lyon" -> if (postal.startsWith("690") && number in 1..9) number else null
                "marseille" -> if (postal.startsWith("130") && number in 1..16) number else null
                else -> null
            }
        }
    }
}

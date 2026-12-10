package lab.doppio.bloom.core.location

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The formats sources really write: the job board and GitHub fixtures, BODACC, the BOAMP buyers, and the usual French spellings. */
class LocationsTest {
    private val idf = "Île-de-France"
    private val ara = "Auvergne-Rhône-Alpes"

    private fun places(raw: String): List<Place> = Locations.parse(raw)!!.places

    private fun place(raw: String): Place = places(raw).single()

    @Test
    fun `une adresse française se lit en ville, code postal, département et région`() {
        val table = mapOf(
            "75008 Paris" to Place("Paris", "75008", "75", idf, "FR", 8),
            "Paris 8e" to Place("Paris", null, "75", idf, "FR", 8),
            "PARIS 08" to Place("Paris", null, "75", idf, "FR", 8),
            "Paris 8ème arrondissement" to Place("Paris", null, "75", idf, "FR", 8),
            "Lyon 3e" to Place("Lyon", null, "69", ara, "FR", 3),
            "13001 Marseille" to Place("Marseille", "13001", "13", "Provence-Alpes-Côte d'Azur", "FR", 1),
            "Lyon (69)" to Place("Lyon", null, "69", ara, "FR"),
            "Paris Cedex 08" to Place("Paris", null, "75", idf, "FR"),
            "38000 Grenoble, France" to Place("Grenoble", "38000", "38", ara, "FR"),
            "Metz" to Place("Metz", null, "57", "Grand Est", "FR"),
            "NANTES" to Place("Nantes", null, "44", "Pays de la Loire", "FR"),
            "Saint-Étienne" to Place("Saint-Étienne", null, "42", ara, "FR"),
            "St Etienne" to Place("Saint-Étienne", null, "42", ara, "FR"),
            "Greater Paris Area" to Place("Paris", null, "75", idf, "FR"),
            "Paris Region, France" to Place("Paris", null, "75", idf, "FR"),
        )
        table.forEach { (raw, expected) -> assertEquals(expected, place(raw), raw) }
    }

    @Test
    fun `les formats de France Travail sont lus, avec le code postal donné à part`() {
        assertEquals(Place("Paris", null, "75", idf, "FR", 8), place("75 - PARIS 08"))
        assertEquals(Place("Lyon", null, "69", ara, "FR", 3), place("69 - LYON 03"))
        assertEquals(Place("Bordeaux", null, "33", "Nouvelle-Aquitaine", "FR"), place("33 - BORDEAUX"))
        assertEquals(Place("Saint-Denis", null, "974", "La Réunion", "FR"), place("974 - SAINT DENIS"))
        assertEquals(Place(null, null, null, null, "FR"), place("France"))
        assertEquals(Place("Paris", "75008", "75", idf, "FR", 8), Locations.parse("75 - PARIS 08", postalCode = "75008")!!.places.single())
    }

    @Test
    fun `un département, une région ou un pays seuls sont reconnus, sous toutes leurs graphies`() {
        val table = mapOf(
            "Île-de-France" to Place(null, null, null, idf, "FR"),
            "ILE DE FRANCE" to Place(null, null, null, idf, "FR"),
            "IDF" to Place(null, null, null, idf, "FR"),
            "Hauts-de-Seine (92)" to Place(null, null, "92", idf, "FR"),
            "Hauts de Seine" to Place(null, null, "92", idf, "FR"),
            "Seine-et-Marne (77)" to Place(null, null, "77", idf, "FR"),
            "Seine et Marne" to Place(null, null, "77", idf, "FR"),
            "Occitanie" to Place(null, null, null, "Occitanie", "FR"),
            "PACA" to Place(null, null, null, "Provence-Alpes-Côte d'Azur", "FR"),
            "Rhône-Alpes" to Place(null, null, null, ara, "FR"),
            "Toute la France" to Place(null, null, null, null, "FR"),
            "FR" to Place(null, null, null, null, "FR"),
            "FRA" to Place(null, null, null, null, "FR"),
            "Paris, FR" to Place("Paris", null, "75", idf, "FR"),
        )
        table.forEach { (raw, expected) -> assertEquals(expected, place(raw), raw) }
    }

    @Test
    fun `la Corse se coupe à 20200 et l'outre-mer garde ses trois chiffres`() {
        assertEquals(Place("Ajaccio", "20000", "2A", "Corse", "FR"), place("20000 Ajaccio"))
        assertEquals(Place("Bastia", "20200", "2B", "Corse", "FR"), place("20200 Bastia"))
        assertEquals(Place("Bastia", null, "2B", "Corse", "FR"), place("Bastia"))
        assertEquals(Place("Ajaccio", null, "2A", "Corse", "FR"), place("Ajaccio (2A)"))
        assertEquals(Place("Saint-Denis", "97400", "974", "La Réunion", "FR"), place("97400 Saint-Denis"))
        assertEquals(Place("Fort-de-France", "97200", "972", "Martinique", "FR"), place("97200 Fort-de-France"))
        assertEquals(Place("Nouméa", "98800", "988", "Nouvelle-Calédonie", "FR"), place("98800 Nouméa"))
        assertEquals(Place(null, null, null, "Guyane", "FR"), place("Guyane"))
        assertEquals("MC", place("98000 Monaco").country)
    }

    @Test
    fun `les lieux étrangers des tableaux d'offres sont reconnus comme hors de France`() {
        // Strings of the recorded Greenhouse, Lever, Ashby and SmartRecruiters responses
        val table = mapOf(
            "Paris, Paris, France" to Place("Paris", null, "75", idf, "FR"),
            "Paris, France" to Place("Paris", null, "75", idf, "FR"),
            "Berlin, Berlin, Germany" to Place("Berlin", null, null, null, "DE"),
            "Berlin, Germany" to Place("Berlin", null, null, null, "DE"),
            "São Paulo, Brazil" to Place("São Paulo", null, null, null, "BR"),
            "Montreal, QC, Canada" to Place("Montreal", null, null, null, "CA"),
            "10115 Berlin" to Place("Berlin", "10115", null, null, "DE"),
            "London" to Place("London", null, null, null, "GB"),
            "Genève" to Place("Genève", null, null, null, "CH"),
            "Paris, Texas, USA" to Place("Paris", null, null, null, "US"),
        )
        table.forEach { (raw, expected) -> assertEquals(expected, place(raw), raw) }
        assertEquals(false, Locations.parse("Montreal, QC, Canada")!!.inFrance)
        assertEquals(true, Locations.parse("Paris, Paris, France")!!.inFrance)
    }

    @Test
    fun `le télétravail se lit à part du lieu`() {
        val table = mapOf(
            "Remote - France" to (WorkMode.REMOTE to listOf(Place(null, null, null, null, "FR"))),
            "Remote (France)" to (WorkMode.REMOTE to listOf(Place(null, null, null, null, "FR"))),
            "France (Remote)" to (WorkMode.REMOTE to listOf(Place(null, null, null, null, "FR"))),
            "Remote-France" to (WorkMode.REMOTE to listOf(Place(null, null, null, null, "FR"))),
            "Full remote, Germany" to (WorkMode.REMOTE to listOf(Place(null, null, null, null, "DE"))),
            "Remote" to (WorkMode.REMOTE to emptyList()),
            "100% remote" to (WorkMode.REMOTE to emptyList()),
            "Worldwide" to (WorkMode.REMOTE to emptyList()),
            "Remote - EMEA" to (WorkMode.REMOTE to emptyList()),
            "Télétravail" to (WorkMode.REMOTE to emptyList()),
            "Télétravail partiel" to (WorkMode.HYBRID to emptyList()),
            "Hybrid" to (WorkMode.HYBRID to emptyList()),
            "Paris (Hybrid)" to (WorkMode.HYBRID to listOf(Place("Paris", null, "75", idf, "FR"))),
            "Paris - hybride" to (WorkMode.HYBRID to listOf(Place("Paris", null, "75", idf, "FR"))),
            "Lyon, télétravail partiel possible" to (WorkMode.HYBRID to listOf(Place("Lyon", null, "69", ara, "FR"))),
            "Sur site, Nantes" to (WorkMode.ON_SITE to listOf(Place("Nantes", null, "44", "Pays de la Loire", "FR"))),
        )
        table.forEach { (raw, expected) ->
            val location = Locations.parse(raw)!!
            assertEquals(expected, location.workMode to location.places, raw)
        }
        assertNull(Locations.parse("Remote")!!.inFrance)
        assertNull(Locations.parse("Télétravail partiel")!!.inFrance)
        assertNull(Locations.parse("Paris")!!.workMode)
    }

    @Test
    fun `une liste donne un lieu par élément`() {
        val table = mapOf(
            "Paris or Berlin" to listOf("Paris" to "FR", "Berlin" to "DE"),
            "Paris / Lyon" to listOf("Paris" to "FR", "Lyon" to "FR"),
            "Paris; Lyon; Nantes" to listOf("Paris" to "FR", "Lyon" to "FR", "Nantes" to "FR"),
            "Paris, Lyon" to listOf("Paris" to "FR", "Lyon" to "FR"),
            "Paris et Lyon" to listOf("Paris" to "FR", "Lyon" to "FR"),
            "Lyon (69) ou Remote" to listOf("Lyon" to "FR"),
            "Paris, France, Berlin, Germany" to listOf("Paris" to "FR", "Berlin" to "DE"),
            "Paris | London" to listOf("Paris" to "FR", "London" to "GB"),
        )
        table.forEach { (raw, expected) -> assertEquals(expected, places(raw).map { it.city to it.country }, raw) }
        assertEquals(true, Locations.parse("Paris or Berlin")!!.inFrance)
        assertEquals(false, Locations.parse("Berlin or Munich")!!.inFrance)
        assertEquals(WorkMode.REMOTE, Locations.parse("Lyon (69) ou Remote")!!.workMode)
    }

    @Test
    fun `un nom inconnu reste inconnu, jamais la France`() {
        assertEquals(Place("Gières", null, null, null, null), place("Gières"))
        assertNull(Locations.parse("Gières")!!.inFrance)
        assertNull(Locations.parse("EMEA")!!.inFrance)
        assertEquals(emptyList(), places("Europe"))
        assertNull(Locations.parse(null))
        assertNull(Locations.parse("   "))
        // A postal code with no other clue is read as French: the 5-digit code is the French one
        assertEquals(Place(null, "38610", "38", ara, "FR"), place("38610"))
    }

    @Test
    fun `les départements se lisent dans un code postal et dans un nom d'acheteur`() {
        assertEquals("75", Locations.departmentOfPostalCode("75008"))
        assertEquals("2A", Locations.departmentOfPostalCode("20137"))
        assertEquals("2B", Locations.departmentOfPostalCode("20600"))
        assertEquals("971", Locations.departmentOfPostalCode("97110"))
        assertNull(Locations.departmentOfPostalCode("96000"))
        assertNull(Locations.departmentOfPostalCode("7500"))
        assertEquals("04", Locations.trailingDepartment("Communauté de Communes de la Vallée de l'Ubaye Serre Ponçon (04)"))
        assertEquals("2A", Locations.trailingDepartment("Commune de Porto-Vecchio (2a)"))
        assertNull(Locations.trailingDepartment("MAIRIE DE COUTRAS"))
        assertNull(Locations.trailingDepartment("Société (999)"))
    }
}

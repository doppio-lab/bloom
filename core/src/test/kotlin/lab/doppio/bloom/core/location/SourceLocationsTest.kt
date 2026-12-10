package lab.doppio.bloom.core.location

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import lab.doppio.bloom.core.discovery.BoardProvider
import lab.doppio.bloom.core.discovery.Boamp
import lab.doppio.bloom.core.discovery.Bodacc
import lab.doppio.bloom.core.discovery.GitHub
import lab.doppio.bloom.core.discovery.JobBoards
import lab.doppio.bloom.core.discovery.Registry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What each source now yields as a place, on the responses recorded from the live sources. */
class SourceLocationsTest {
    private fun json(name: String): JsonElement = Json.parseToJsonElement(javaClass.getResource("/fixtures/$name")!!.readText())

    private fun summary(provider: BoardProvider, fixture: String) =
        JobBoards.parse(provider, json(fixture)).map { it.location to it.place?.inFrance }

    @Test
    fun `les offres des tableaux d'emploi disent si elles sont en France`() {
        assertEquals(
            listOf("Paris, Paris, France" to true, "Berlin, Berlin, Germany" to false, "Metz" to true),
            summary(BoardProvider.GREENHOUSE, "greenhouse.json"),
        )
        assertEquals(listOf("Paris, France" to true, "São Paulo, Brazil" to false), summary(BoardProvider.LEVER, "lever.json"))
        assertEquals(listOf("Paris, France" to true, "Berlin, Germany" to false), summary(BoardProvider.ASHBY, "ashby.json"))
        assertEquals(listOf(false), summary(BoardProvider.SMARTRECRUITERS, "smartrecruiters.json").map { it.second }.distinct())
    }

    @Test
    fun `une organisation GitHub est française quand son lieu le dit`() {
        val org = GitHub.parseOrg(json("github_org.json").jsonObject)!!
        assertEquals(true, org.inFrance)
        assertEquals(false, org.copy(location = "Berlin").inFrance)
        assertEquals(false, org.copy(location = null).inFrance)
    }

    @Test
    fun `BODACC donne l'adresse de l'annonce en ville, code postal, département et région`() {
        val notice = json("bodacc.json").jsonObject["results"]!!.jsonArray.mapNotNull { Bodacc.parse(it.jsonObject) }.first()
        assertEquals(
            Place("Paris", "75002", "75", "Île-de-France", "FR", 2),
            notice.place!!.places.single(),
        )
    }

    @Test
    fun `BOAMP donne le département écrit après le nom de l'acheteur`() {
        val tenders = json("boamp.json").jsonObject["results"]!!.jsonArray.mapNotNull { Boamp.parse(it.jsonObject) }
        assertEquals("04", tenders.first { it.buyer.startsWith("Communauté de Communes de la Vallée") }.department)
        assertNull(tenders.first { it.buyer == "MAIRIE DE COUTRAS" }.department)
    }

    @Test
    fun `l'annuaire donne le siège quand l'enregistrement le porte`() {
        val record = Json.parseToJsonElement("""{"siege":{"code_postal":"69003","libelle_commune":"LYON 3EME"}}""").jsonObject
        assertEquals(Place("Lyon", "69003", "69", "Auvergne-Rhône-Alpes", "FR", 3), Registry.headquarters(record)!!.places.single())
        assertNull(Registry.headquarters(Json.parseToJsonElement("""{"siren":"1"}""").jsonObject))
    }
}

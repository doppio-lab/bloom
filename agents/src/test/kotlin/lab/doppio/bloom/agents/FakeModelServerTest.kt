package lab.doppio.bloom.agents

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

/** The server used to check the providers: a mistake here would hide a mistake there. */
class FakeModelServerTest {
    private val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()

    private fun post(url: String, body: String = "{}"): HttpResponse<String> = client.send(
        HttpRequest.newBuilder(URI("$url/v1/x")).header("X-Key", "k").timeout(Duration.ofSeconds(5)).POST(HttpRequest.BodyPublishers.ofString(body)).build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    @Test
    fun `les réponses suivent le script et la dernière se répète`() = FakeModelServer(Answer("a"), Answer("b", status = 429)).use { server ->
        assertEquals(listOf(200 to "a", 429 to "b", 429 to "b"), List(3) { post(server.url).let { it.statusCode() to it.body() } })
    }

    @Test
    fun `chaque requête est gardée avec son chemin, ses en-têtes et son corps`() = FakeModelServer(Answer("a")).use { server ->
        post(server.url, """{"model":"m"}""")
        val request = server.requests.single()
        assertEquals("/v1/x", request.path)
        assertEquals("k", request.headers["x-key"])
        assertEquals("""{"model":"m"}""", request.body.toString())
    }

    @Test
    fun `une connexion est réutilisée après une réponse, et coupée sans réponse quand le script le demande`() =
        FakeModelServer(Answer("a"), Answer("a"), Answer(dropped = true), Answer("a")).use { server ->
            repeat(2) { post(server.url) }
            assertFailsWith<IOException> { post(server.url) }
            post(server.url)
            assertEquals(4, server.requests.size)
            assertEquals(1, server.requests.take(3).map { it.connection }.toSet().size)
            assertNotEquals(server.requests[2].connection, server.requests[3].connection)
        }

    @Test
    fun `une réponse lente laisse le client abandonner`() = FakeModelServer(Answer("a", delayMs = 7_000)).use { server ->
        assertFailsWith<IOException> { post(server.url) }
        assertEquals(1, server.requests.size)
    }
}

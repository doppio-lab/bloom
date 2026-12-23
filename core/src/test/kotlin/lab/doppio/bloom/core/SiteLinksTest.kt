package lab.doppio.bloom.core

import lab.doppio.bloom.core.discovery.SiteLinks
import lab.doppio.bloom.core.port.WebLink
import kotlin.test.Test
import kotlin.test.assertEquals

class SiteLinksTest {
    private fun link(url: String, label: String = "") = WebLink(label, url)

    @Test
    fun `les pages carrières passent d'abord, puis le blog tech, puis le reste dans l'ordre de la page`() {
        val links = listOf(
            link("https://acme.fr/produit", "Produit"), link("https://acme.fr/blog", "Blog"), link("https://acme.fr/tarifs", "Tarifs"),
            link("https://acme.fr/nous-rejoindre", "On recrute"), link("https://careers.acme.fr/", "Équipe"),
        )
        assertEquals(
            listOf("https://acme.fr/nous-rejoindre", "https://careers.acme.fr/", "https://acme.fr/blog", "https://acme.fr/produit", "https://acme.fr/tarifs"),
            SiteLinks.ranked(links, 10).map { it.url },
        )
        assertEquals(2, SiteLinks.ranked(links, 2).size)
    }

    @Test
    fun `le nom de domaine ne compte pas, sinon tout le site d'acmetech serait du blog tech`() {
        val links = listOf(link("https://acmetech.fr/tarifs"), link("https://www.acmetech.fr/carrieres"))
        assertEquals(listOf("https://www.acmetech.fr/carrieres", "https://acmetech.fr/tarifs"), SiteLinks.ranked(links, 10).map { it.url })
        assertEquals(listOf("https://www.acmetech.fr/carrieres"), SiteLinks.sections(links.map { it.url }, 10))
    }

    @Test
    fun `d'un sitemap seules restent les pages carrières et blog, la rubrique avant ses articles`() {
        val urls = listOf(
            "https://acme.fr/", "https://acme.fr/blog/2025/notre-migration-kotlin", "https://acme.fr/blog",
            "https://acme.fr/mentions-legales", "https://acme.fr/jobs/dev-ios", "https://acme.fr/jobs",
        )
        assertEquals(
            listOf("https://acme.fr/jobs", "https://acme.fr/jobs/dev-ios", "https://acme.fr/blog", "https://acme.fr/blog/2025/notre-migration-kotlin"),
            SiteLinks.sections(urls, 10),
        )
        assertEquals(listOf("https://acme.fr/jobs"), SiteLinks.sections(urls, 1))
    }
}

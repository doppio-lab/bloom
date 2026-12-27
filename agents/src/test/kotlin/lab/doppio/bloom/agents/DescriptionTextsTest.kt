package lab.doppio.bloom.agents

import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.reflect.KClass
import kotlin.reflect.full.findAnnotation
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Every description the model reads about a tool or a structured output (class, function, parameter, field),
 * pinned in one golden file taken from the code before the texts moved out of the annotations' call sites.
 */
class DescriptionTextsTest {
    private fun StringBuilder.tools(type: KClass<*>, specs: List<ToolSpec>) {
        val name = type.simpleName
        appendLine("$name: ${type.findAnnotation<Described>()!!.text}")
        specs.sortedBy { it.name }.forEach { tool ->
            appendLine("$name.${tool.name}: ${tool.description}")
            tool.parameters.getValue("properties").jsonObject.forEach { (field, schema) ->
                appendLine("$name.${tool.name}($field): ${schema.jsonObject.getValue("description").jsonPrimitive.content}")
            }
        }
    }

    private fun List<Annotation>.text() = filterIsInstance<Described>().singleOrNull()?.text

    private fun StringBuilder.output(name: String, type: SerialDescriptor) {
        type.annotations.text()?.let { appendLine("$name: $it") }
        (0 until type.elementsCount).sortedBy { type.getElementName(it) }.forEach { field ->
            appendLine("$name.${type.getElementName(field)}: ${type.getElementAnnotations(field).text()}")
        }
    }

    @Test
    fun `tool and structured output descriptions are the pinned ones`() {
        val golden = checkNotNull(javaClass.getResource("/prompts/descriptions.txt")) { "missing golden descriptions" }.readText()
        val rendered = buildString {
            tools(SiteResearchTools::class, siteTools().specs)
            tools(MetricsTools::class, metricsTools().specs)
            output("DraftOutput", WriterAgent.DraftOutput.serializer().descriptor)
            output("DossierOutput", ResearchAgent.DossierOutput.serializer().descriptor)
            output("Hypothesis", ResearchAgent.Hypothesis.serializer().descriptor)
            output("Classification", ReplyClassifierAgent.Classification.serializer().descriptor)
            output("ReplyOutput", DemandReplyAgent.ReplyOutput.serializer().descriptor)
            output("PlanOutput", DemandResearchAgent.PlanOutput.serializer().descriptor)
        }
        assertEquals(golden, rendered)
    }
}

/** The tools of both agents, to read their descriptions: nothing behind them. */
fun siteTools() = SiteResearchTools(1, "acme.fr", FakeWebPages(emptyMap()), fixedClock)

fun metricsTools(): MetricsTools {
    val noDeals = object : lab.doppio.bloom.core.port.DealRepository {
        override suspend fun upsertDeal(d: lab.doppio.bloom.core.model.Deal): Long = error("not used")
        override suspend fun deals(): List<lab.doppio.bloom.core.model.Deal> = error("not used")
    }
    return MetricsTools(FakeEventRepository(), FakeAccountRepository(emptyList()), noDeals, FakeFactRepository(emptyList()), FakeAgentRunRepository(), fixedClock)
}

package lab.doppio.bloom.agents

import kotlinx.schema.generator.core.ir.DescriptionExtractor
import kotlinx.schema.generator.json.serialization.SerializationClassJsonSchemaGenerator
import kotlinx.schema.generator.json.serialization.SerializationClassSchemaIntrospector
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialInfo
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** What the model reads about a structured output, one of its fields or an argument of a tool. */
@OptIn(ExperimentalSerializationApi::class)
@SerialInfo
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.CLASS)
annotation class Described(val text: String)

/**
 * The JSON a model must answer with, described under its [name] in $defs. The order of the keys is kept: the model
 * reads this text too, in the prompt of a server that cannot follow a schema.
 */
class OutputSchema(val name: String, val json: JsonObject) {
    /** The same schema for a server that wants every field required and the answer itself at the root. */
    fun strict(): OutputSchema {
        val types = json.getValue(DEFINITIONS).jsonObject.mapValues { (_, type) ->
            val fields = type.jsonObject.getValue(PROPERTIES).jsonObject.keys
            JsonObject(type.jsonObject + (REQUIRED to JsonArray(fields.map(::JsonPrimitive))))
        }
        return OutputSchema(name, JsonObject(json - REF + (DEFINITIONS to JsonObject(types)) + types.getValue(name)))
    }

    companion object {
        private const val ID = "\$id"
        private const val DEFINITIONS = "\$defs"
        private const val REF = "\$ref"
        private const val PROPERTIES = "properties"
        private const val ITEMS = "items"
        private const val REQUIRED = "required"
        private const val CLOSED = "additionalProperties"
        private val KEY_ORDER = listOf(REF, "type", ITEMS, PROPERTIES, REQUIRED, CLOSED, "description")

        private val EMPTY_OBJECT = mapOf(PROPERTIES to JsonObject(emptyMap()), REQUIRED to JsonArray(emptyList()))

        private val generator = SerializationClassJsonSchemaGenerator(
            introspectorConfig = SerializationClassSchemaIntrospector.Config(object : DescriptionExtractor {
                override fun extract(annotations: List<Annotation>): String? = annotations.filterIsInstance<Described>().firstOrNull()?.text
            }),
        )

        fun of(type: SerialDescriptor): OutputSchema {
            val name = type.serialName.substringAfterLast('.')
            val generated = generate(type)
            // The library describes the answer at the root and only the types it uses in $defs
            val types = generated[DEFINITIONS]?.jsonObject.orEmpty() + (name to JsonObject(generated - "\$schema" - ID - DEFINITIONS))
            val definitions = JsonObject(types.mapValues { (_, it) -> ordered(it.jsonObject) })
            return OutputSchema(name, JsonObject(mapOf(ID to JsonPrimitive(name), DEFINITIONS to definitions, REF to JsonPrimitive("#/$DEFINITIONS/$name"))))
        }

        /** The arguments of a tool: a plain object with its fields. */
        fun ofArguments(type: SerialDescriptor): JsonObject = JsonObject(ordered(generate(type)).filterKeys { it in setOf("type", PROPERTIES, REQUIRED) })

        private fun generate(type: SerialDescriptor) = Json.parseToJsonElement(generator.encodeToString(generator.generateSchema(type))).jsonObject

        private fun ordered(type: JsonObject): JsonObject {
            // The library leaves out the empty ones
            val node = if (type["type"] == JsonPrimitive("object")) EMPTY_OBJECT + type else type
            return JsonObject((KEY_ORDER.filter { it in node } + (node.keys - KEY_ORDER.toSet())).associateWith { key ->
                val value = node.getValue(key)
                when (key) {
                    PROPERTIES -> JsonObject(value.jsonObject.mapValues { (_, field) -> ordered(field.jsonObject) })
                    ITEMS -> ordered(value.jsonObject)
                    else -> value
                }
            })
        }
    }
}

/** Reads what a model wrote: forgiving on the form (unknown fields, quoted numbers), never on a missing field. */
@OptIn(ExperimentalSerializationApi::class)
internal object ModelJson {
    val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
        explicitNulls = false
        prettyPrint = true
    }

    /** Models often put their JSON between Markdown fences: removing them here saves a repair. */
    fun <T> decode(type: KSerializer<T>, text: String): T {
        val answer = text.trim()
        val fence = FENCES.firstOrNull { answer.startsWith(it) } ?: return json.decodeFromString(type, answer)
        return json.decodeFromString(type, answer.removePrefix(fence).removeSuffix(fence.removeSuffix("json")).trim())
    }

    private val FENCES = listOf("```json", "```", "`", "~~~json", "~~~")
}

/** What Bloom adds to a structured call: the format when the server cannot follow a schema, and the request for a repair. */
internal object StructuredTexts {
    fun format(schema: OutputSchema) =
        "## NEXT MESSAGE OUTPUT FORMAT\nThe output in the next message MUST ADHERE TO ${schema.name} format.\n\n" + definition(schema)

    fun repairSystem(schema: OutputSchema) = """
        You are agent responsible for converting incorrectly generated LLM Structured Output into valid format that adheres to the given schema.
        Your sole responsibility is to fix the generated content to conform to the given schema.
        ## PROCESS
        - Evaluate what parts are incorrect and fix them.
        - Drop unknown fields and come-up with values for missing fields based on semantics.
        - Carefully check the types of the fields and fix if any are incorrect.
        - Utilize the provided exception to determine the possible error, but do not forget about other possible mistakes.
        ## KEY PRINCIPLES
        - You MUST stick to the original data, make as few changes as possible to convert it into valid schema.
        - Do not drop, alter or change any semantic data unless it is necessary to fit into schema.
        ## RESULT
        Provide ONLY the fixed structured data, WITHOUT any comments and backticks.
        ## DEFINITION
    """.trimIndent() + definition(schema)

    fun repairUser(error: String, answer: String) = "## EXCEPTION\n```\n$error\n```\n## CONTENT\n```\n$answer\n```"

    private fun definition(schema: OutputSchema) =
        "### DEFINITION OF ${schema.name}\n" +
            "The ${schema.name} format is defined only and solely with JSON, without any additional characters, comments, backticks or anything similar.\n\n" +
            "You must adhere to the following JSON schema:\n${ModelJson.json.encodeToString(JsonObject.serializer(), schema.json)}\n\n" +
            "## RESULT\n" +
            "Provide ONLY the resulting JSON, WITHOUT ANY free text comments, backticks, or other symbols.\n" +
            "Output should start with { and end with }\n"
}

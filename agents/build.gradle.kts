plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":core"))
    implementation(libs.koog.agents)
    // Plain libraries: no Spring Boot, no Spring container
    implementation(platform(libs.spring.ai.bom))
    implementation(libs.spring.ai.anthropic)
    implementation(libs.spring.ai.ollama)
    implementation(libs.spring.ai.openai)
    api(platform(libs.jackson.bom))
    implementation(libs.kotlinx.schema.generator.json)
    testImplementation(kotlin("test"))
    testImplementation(libs.coroutines.test)
    testImplementation(libs.logback)
}

// Spring AI reads these by itself when a setting is left out: the test then fails here instead of reaching a provider
val noProvider = mapOf(
    "ANTHROPIC_BASE_URL" to "http://127.0.0.1:9",
    "OPENAI_BASE_URL" to "http://127.0.0.1:9",
    "ANTHROPIC_API_KEY" to "from-environment",
    "ANTHROPIC_AUTH_TOKEN" to "from-environment",
    "OPENAI_API_KEY" to "from-environment",
)

tasks.test {
    useJUnitPlatform { excludeTags("ollama", "paid") }
    environment(noProvider)
}

/** Tests that call a real model: started by hand, never by `build`, and never skipped as already done. */
fun liveTest(name: String, tag: String, what: String) = tasks.register<Test>(name) {
    group = "verification"
    description = what
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags(tag) }
    testLogging.showStandardStreams = true
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
}

liveTest("compareEngines", "ollama", "Compares Koog and Spring AI on the local Ollama, for about 45 minutes. Free.").configure { environment(noProvider) }

liveTest("paidAnthropicTest", "paid", "Calls Anthropic with a real key: 14 calls at most, about $0.13. Started by the owner only.").configure {
    notCompatibleWithConfigurationCache("the key of the owner must not be written to disk")
}

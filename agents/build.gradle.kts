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

tasks.test {
    // Spring AI reads these by itself when a setting is left out: the test then fails here instead of reaching a provider
    environment(
        "ANTHROPIC_BASE_URL" to "http://127.0.0.1:9",
        "OPENAI_BASE_URL" to "http://127.0.0.1:9",
        "ANTHROPIC_API_KEY" to "from-environment",
        "ANTHROPIC_AUTH_TOKEN" to "from-environment",
        "OPENAI_API_KEY" to "from-environment",
    )
}

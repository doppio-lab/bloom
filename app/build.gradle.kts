plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktor)
}

application {
    mainClass.set("lab.doppio.bloom.app.ApplicationKt")
}

// Built by `build`, used by nothing (the image runs installDist): with Spring AI it holds more than 65,535 files
tasks.shadowJar { isZip64 = true }

dependencies {
    implementation(project(":core"))
    implementation(project(":data"))
    implementation(project(":agents"))
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.auth)
    implementation(libs.ktor.server.call.logging)
    implementation(libs.ktor.server.compression)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.server.rate.limit)
    implementation(libs.ktor.serialization.json)
    implementation(libs.koin.ktor)
    implementation(libs.koin.slf4j)
    implementation(libs.angus.mail)
    implementation(libs.jsoup)
    implementation(libs.logback)
    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.koin.test)
    testImplementation(libs.koin.test.junit5)
    testImplementation(testFixtures(project(":core")))
}

tasks.test {
    // As in agents: a setting left out must fail here, not reach a provider
    environment(
        "ANTHROPIC_BASE_URL" to "http://127.0.0.1:9",
        "OPENAI_BASE_URL" to "http://127.0.0.1:9",
        "ANTHROPIC_API_KEY" to "from-environment",
        "ANTHROPIC_AUTH_TOKEN" to "from-environment",
        "OPENAI_API_KEY" to "from-environment",
    )
}

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":core"))
    api(libs.koog.agents)
    api(platform(libs.jackson.bom))
    testImplementation(kotlin("test"))
    testImplementation(libs.coroutines.test)
}

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":experiment-core"))
    api(project(":rules-core"))
    api(project(":purchases-core"))
    api(libs.coroutines.core)
    api(libs.serialization.json)
    testImplementation(kotlin("test"))
    testImplementation(libs.coroutines.test)
    testImplementation(project(":campaign-testing"))
    testImplementation(project(":purchases-testing"))
}

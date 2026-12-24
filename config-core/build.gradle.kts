plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":experiment-core"))
    api(project(":rules-core"))
    api(libs.coroutines.core)
    api(libs.serialization.json)
    testImplementation(kotlin("test"))
    testImplementation(project(":config-testing"))
    testImplementation(libs.coroutines.test)
}

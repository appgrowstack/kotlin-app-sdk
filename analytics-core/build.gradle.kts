plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":environment-core"))
    api(libs.coroutines.core)
    implementation(libs.serialization.json)
    testImplementation(kotlin("test"))
    testImplementation(libs.coroutines.test)
}

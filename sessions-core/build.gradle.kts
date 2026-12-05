plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    implementation(project(":experiment-core"))
    testImplementation(kotlin("test"))
}

plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":environment-core"))
    implementation(project(":experiment-core"))
    testImplementation(kotlin("test"))
}

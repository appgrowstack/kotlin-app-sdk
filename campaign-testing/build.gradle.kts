plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":campaign-core"))
    api(project(":purchases-testing"))
}

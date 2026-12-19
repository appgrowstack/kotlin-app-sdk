plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":screens-core"))
    api(project(":purchases-testing"))
}

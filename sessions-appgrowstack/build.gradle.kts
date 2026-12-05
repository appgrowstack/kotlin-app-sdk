plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":appgrowstack-core"))
    api(project(":sessions-core"))
    testImplementation(kotlin("test"))
}

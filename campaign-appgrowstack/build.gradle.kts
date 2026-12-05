plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":appgrowstack-core"))
    api(project(":campaign-core"))
    testImplementation(kotlin("test"))
    testImplementation(libs.coroutines.test)
}

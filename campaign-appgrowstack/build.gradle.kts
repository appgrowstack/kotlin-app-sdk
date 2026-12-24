plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":appgrowstack-core"))
    api(project(":campaign-core"))
    api(project(":config-core"))
    testImplementation(project(":campaign-testing"))
    testImplementation(kotlin("test"))
    testImplementation(libs.coroutines.test)
}

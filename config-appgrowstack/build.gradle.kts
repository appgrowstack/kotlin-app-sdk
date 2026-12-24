plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":appgrowstack-core"))
    api(project(":config-core"))
    testImplementation(kotlin("test"))
    testImplementation(project(":config-testing"))
    testImplementation(libs.coroutines.test)
}

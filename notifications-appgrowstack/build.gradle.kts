plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":appgrowstack-core"))
    api(project(":notifications-core"))
    testImplementation(kotlin("test"))
    testImplementation(libs.coroutines.test)
}

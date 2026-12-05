plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":appgrowstack-core"))
    api(project(":campaign-core"))
    api(project(":config-core"))
    api(project(":screens-core"))
    testImplementation(project(":screens-testing"))
    testImplementation(kotlin("test"))
    testImplementation(libs.coroutines.test)
}

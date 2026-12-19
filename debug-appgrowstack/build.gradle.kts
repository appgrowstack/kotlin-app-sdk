plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":debug-core"))
    api(project(":appgrowstack-core"))
    api(project(":purchases-core"))
    api(project(":campaign-core"))
    api(project(":screens-core"))
    implementation(project(":screens-appgrowstack"))
    api(project(":analytics-core"))
    testImplementation(kotlin("test"))
    testImplementation(libs.coroutines.test)
    testImplementation(project(":purchases-testing"))
    testImplementation(project(":purchases-appgrowstack"))
    testImplementation(project(":screens-testing"))
}

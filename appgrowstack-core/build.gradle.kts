plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":rules-core"))
    api(project(":environment-core"))
    api(libs.coroutines.core)
    api(libs.serialization.json)
    testImplementation(kotlin("test"))
    testImplementation(project(":campaign-appgrowstack"))
    testImplementation(project(":config-appgrowstack"))
    testImplementation(project(":links-appgrowstack"))
    testImplementation(project(":media-appgrowstack"))
    testImplementation(project(":notices-appgrowstack"))
    testImplementation(project(":notifications-appgrowstack"))
    testImplementation(project(":purchases-appgrowstack"))
    testImplementation(project(":sessions-appgrowstack"))
    testImplementation(project(":support-appgrowstack"))
    testImplementation(libs.coroutines.test)
}

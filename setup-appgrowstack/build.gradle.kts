plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":action-core"))
    api(project(":analytics-core"))
    api(project(":campaign-appgrowstack"))
    api(project(":config-appgrowstack"))
    api(project(":launch-core"))
    api(project(":links-appgrowstack"))
    api(project(":sessions-appgrowstack"))
    testImplementation(kotlin("test"))
    testImplementation(project(":campaign-testing"))
    testImplementation(libs.coroutines.test)
}

plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

application {
    mainClass.set("com.appgrowstack.flow.MainKt")
}

dependencies {
    implementation(project(":appgrowstack-core"))
    implementation(project(":campaign-core"))
    implementation(project(":config-core"))
    implementation(project(":config-appgrowstack"))
    implementation(project(":media-core"))
    implementation(project(":media-appgrowstack"))
    implementation(project(":links-core"))
    implementation(project(":sessions-core"))
    implementation(project(":sessions-appgrowstack"))
    implementation(project(":purchases-core"))
    implementation(project(":purchases-testing"))
    implementation(project(":purchases-appgrowstack"))
    implementation(project(":screens-core"))
    implementation(project(":screens-appgrowstack"))
    implementation(project(":debug-core"))
    implementation(project(":debug-appgrowstack"))
    implementation(libs.serialization.json)
    implementation(libs.coroutines.core)
}

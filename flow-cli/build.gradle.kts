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
    implementation(libs.serialization.json)
    implementation(libs.coroutines.core)
}

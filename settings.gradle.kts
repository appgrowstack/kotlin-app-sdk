pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "kotlin-app-sdk"

include(
    ":action-core",
    ":analytics-core",
    ":auth-core",
    ":campaign-core",
    ":campaign-testing",
    ":config-core",
    ":config-testing",
    ":debug-core",
    ":environment-core",
    ":experiment-core",
    ":launch-core",
    ":links-core",
    ":media-core",
    ":notices-core",
    ":notifications-core",
    ":purchases-core",
    ":purchases-testing",
    ":review-core",
    ":rules-core",
    ":sessions-core",
    ":support-core",
    ":appgrowstack-core",
    ":campaign-appgrowstack",
    ":config-appgrowstack",
    ":debug-appgrowstack",
    ":links-appgrowstack",
    ":media-appgrowstack",
    ":notices-appgrowstack",
    ":notifications-appgrowstack",
    ":purchases-appgrowstack",
    ":sessions-appgrowstack",
    ":setup-appgrowstack",
    ":support-appgrowstack",
)

if (file("flow-cli").isDirectory) {
    include(":flow-cli")
}

val sdkDirWritten = file("local.properties").let { it.exists() && it.readLines().any { line -> line.startsWith("sdk.dir=") } }
if (sdkDirWritten || providers.gradleProperty("sdk.withAndroid").orNull == "true") {
    include(":action-compose", ":auth-android", ":campaign-android", ":config-compose", ":debug-compose", ":environment-android", ":links-android", ":media-compose", ":notices-compose", ":notifications-android", ":notifications-firebase", ":purchases-play", ":purchases-revenuecat", ":review-android", ":sessions-compose", ":setup-android-appgrowstack")
}

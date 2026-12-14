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
    ":analytics-core",
    ":auth-core",
    ":campaign-core",
    ":config-core",
    ":config-testing",
    ":environment-core",
    ":experiment-core",
    ":links-core",
    ":media-core",
    ":notices-core",
    ":notifications-core",
    ":review-core",
    ":screens-core",
    ":screens-testing",
    ":sessions-core",
    ":support-core",
    ":appgrowstack-core",
    ":campaign-appgrowstack",
    ":config-appgrowstack",
    ":links-appgrowstack",
    ":media-appgrowstack",
    ":notices-appgrowstack",
    ":notifications-appgrowstack",
    ":screens-appgrowstack",
    ":sessions-appgrowstack",
    ":support-appgrowstack",
)

if (file("flow-cli").isDirectory) {
    include(":flow-cli")
}

val sdkDirWritten = file("local.properties").let { it.exists() && it.readLines().any { line -> line.startsWith("sdk.dir=") } }
if (sdkDirWritten || providers.gradleProperty("sdk.withAndroid").orNull == "true") {
    include(":auth-android", ":config-compose", ":environment-android", ":links-android", ":media-compose", ":notices-compose", ":notifications-android", ":notifications-firebase", ":review-android", ":screens-android", ":sessions-compose")
}

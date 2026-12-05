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
    ":auth-core",
    ":campaign-core",
    ":config-core",
    ":config-testing",
    ":links-core",
    ":screens-core",
    ":screens-testing",
    ":sessions-core",
    ":support-core",
    ":appgrowstack-core",
    ":campaign-appgrowstack",
    ":config-appgrowstack",
    ":links-appgrowstack",
    ":screens-appgrowstack",
    ":sessions-appgrowstack",
    ":support-appgrowstack",
)

if (file("flow-cli").isDirectory) {
    include(":flow-cli")
}

val sdkDirWritten = file("local.properties").let { it.exists() && it.readLines().any { line -> line.startsWith("sdk.dir=") } }
if (sdkDirWritten || providers.gradleProperty("sdk.withAndroid").orNull == "true") {
    include(":auth-android", ":screens-android", ":sessions-compose")
}

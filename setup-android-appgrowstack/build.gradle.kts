plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
}

android {
    namespace = "com.appgrowstack.stack.setup.android"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    publishing {
        singleVariant("release") { withSourcesJar() }
    }
}

kotlin {
    explicitApi()
}

dependencies {
    api(project(":setup-appgrowstack"))
    api(project(":environment-android"))
    api(project(":sessions-compose"))
}

publishing {
    publications {
        create<MavenPublication>("release") {
            afterEvaluate { from(components["release"]) }
            artifactId = "setup-android-appgrowstack"
        }
    }
}

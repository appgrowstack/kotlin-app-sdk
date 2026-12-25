plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
}

android {
    namespace = "com.appgrowstack.purchases.play"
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
    api(project(":purchases-core"))
    implementation(libs.play.billing)
    testImplementation(project(":purchases-testing"))
    testImplementation(kotlin("test-junit"))
    testImplementation(libs.coroutines.test)
}

publishing {
    publications {
        create<MavenPublication>("release") {
            afterEvaluate { from(components["release"]) }
            artifactId = "purchases-play"
        }
    }
}

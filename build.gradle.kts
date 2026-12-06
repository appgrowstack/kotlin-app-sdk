import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

subprojects {
    if (name == "flow-cli") return@subprojects
    plugins.withId("org.jetbrains.kotlin.jvm") {
        apply(plugin = "java-library")
        apply(plugin = "maven-publish")

        extensions.configure<KotlinJvmProjectExtension> {
            explicitApi()
            @OptIn(ExperimentalAbiValidation::class)
            abiValidation()
            compilerOptions {
                jvmTarget.set(JvmTarget.JVM_17)
                freeCompilerArgs.add("-Xjdk-release=17")
            }
        }

        extensions.configure<JavaPluginExtension> {
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
            withSourcesJar()
        }

        extensions.configure<SourceSetContainer> {
            named("test") { resources.srcDir(rootProject.file("testdata")) }
        }

        tasks.withType<Test>().configureEach { useJUnitPlatform() }

        extensions.configure<PublishingExtension> {
            publications {
                create<MavenPublication>("release") {
                    from(components["java"])
                    artifactId = project.name
                }
            }
        }
    }
}

import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.kmp.library) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// -Pconvx.buildDirName=<name> puts every module's output in <module>/<name> instead of build/.
// Lets a test instance be built and run while another instance still holds build/libs/*.jar open (Windows file locks).
providers.gradleProperty("convx.buildDirName").orNull?.let { name ->
    allprojects { layout.buildDirectory.set(layout.projectDirectory.dir(name)) }
}

subprojects {
    plugins.withId("org.jetbrains.kotlin.multiplatform") {
        extensions.configure<KotlinMultiplatformExtension> {
            jvmToolchain(21)
        }
    }
}

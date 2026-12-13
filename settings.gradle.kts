pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

// Provision the Java 21 toolchain automatically when the build runs on an older JDK.
// CI pins Java 21 explicitly; this keeps local/self-hosted builds from failing the
// jvmToolchain(21) lookup with "No matching toolchains found".
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.8.0"
}

rootProject.name = "gpu-dev-accelerator-ultimate"

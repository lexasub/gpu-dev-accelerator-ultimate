plugins {
    id("java")
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.intellij.platform)
    alias(libs.plugins.detekt)
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

kotlin {
    jvmToolchain(providers.gradleProperty("javaVersion").get().toInt())
}

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        val localPlatform = file("/opt/openIDE-253.28294.334.8")
        if (localPlatform.isDirectory) {
            local(localPlatform)
        } else {
            create(
                providers.gradleProperty("platformType"),
                providers.gradleProperty("platformVersion"),
            )
        }
        // Optional DAP client integration (OpenIDE/CLion/IDEA) — adapter is ours; UI transport is LSP4IJ.
        // Prefer marketplace coordinate when resolvable; local fallback for offline/dev envs.
        val localLsp4ij = file("/opt/openIDE-Pro-253.28294.334.1022/plugins/lsp4ij")
        if (localLsp4ij.isDirectory) {
            localPlugin(localLsp4ij)
        } else {
            plugin("com.redhat.devtools.lsp4ij:0.30.3")
        }
        pluginVerifier()
        zipSigner()
    }

    compileOnly("com.google.code.gson:gson:2.11.0")

    testImplementation(libs.junit.api)
    testRuntimeOnly(libs.junit.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.mockk)
}

// Exclude IDE-provided libraries from plugin distribution
configurations {
    runtimeClasspath {
        exclude(group = "org.jetbrains.kotlin")
        exclude(group = "org.jetbrains", module = "annotations")
    }
}

intellijPlatform {
    buildSearchableOptions = false

    pluginConfiguration {
        // id and name come from plugin.xml (com.jakubjirak.gpudev.ultimate) — never derive them from pluginGroup.
        version = providers.gradleProperty("pluginVersion")

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = provider { null }
        }
    }

    pluginVerification {
        ides {
            ide("IC", "2025.3")
            ide("CL", "2025.3")
        }
    }

    signing {
        // Configure via environment variables:
        // ORG_GRADLE_PROJECT_signCertificateChain
        // ORG_GRADLE_PROJECT_signPrivateKey
        // ORG_GRADLE_PROJECT_signPassword
    }

    publishing {
        token = providers.environmentVariable("PLUGIN_TOKEN")
    }
}

tasks {
    test {
        useJUnitPlatform()
    }

    wrapper {
        gradleVersion = "8.12"
    }
}

detekt {
    config.setFrom(files("detekt.yml"))
    buildUponDefaultConfig = true
    // Only the hand-written CLikeLexer state machine is baselined (complexity of its scanning
    // functions); splitting it is a risky refactor of a heavily tested lexer.
    baseline = file("detekt-baseline.xml")
}

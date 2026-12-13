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

/**
 * Local IDE installations for offline/air-gapped builds. Opt in explicitly:
 *   ./gradlew -PlocalPlatformPath=/path/to/ide -PlocalLsp4ijPath=/path/to/lsp4ij ...
 * CI never sets these, so it always resolves the published 2025.3 platform and the
 * Marketplace LSP4IJ plugin instead of accidentally picking up a machine-specific /opt copy.
 */
fun localInstallProperty(name: String): File? =
    providers.gradleProperty(name).orNull
        ?.let { file(it) }
        ?.takeIf { it.isDirectory }

dependencies {
    intellijPlatform {
        val localPlatform = localInstallProperty("localPlatformPath")
        if (localPlatform != null) {
            local(localPlatform)
        } else {
            create(
                providers.gradleProperty("platformType"),
                providers.gradleProperty("platformVersion"),
                // Installer coordinates (idea:ideaIC) are not published for every release
                // line (2025.3 has no installer, only the Maven archive), so always use the
                // intellij-repository archive: com.jetbrains.intellij.idea:ideaIC:<version>.
                useInstaller = false,
            )
        }
        // Optional DAP client integration (OpenIDE/CLion/IDEA) — adapter is ours; UI transport is LSP4IJ.
        val localLsp4ij = localInstallProperty("localLsp4ijPath")
        if (localLsp4ij != null) {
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
    testImplementation(libs.mockk) {
        // mockk-dsl pulls kotlinx-coroutines-core 1.6.4. The IntelliJ 2025.3 test JVM
        // attaches the coroutines debug agent from the classpath, so an old copy breaks
        // every test with NoSuchMethodError/ClassNotFoundException before they start.
        // The explicit dependency below supplies the version the platform bundles.
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
    }
    testImplementation(libs.kotlinx.coroutines.core)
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
            // Installer coordinates (idea:ideaIC, idea:ideaIU) are not published for 2025.3,
            // so the verifier must use the Maven archives from intellij-repository.
            ide("IC", "2025.3", useInstaller = false)
            ide("CL", "2025.3", useInstaller = false)
        }
    }

    signing {
        // Defaults come from the Plugin Template environment variables:
        // CERTIFICATE_CHAIN, PRIVATE_KEY, PRIVATE_KEY_PASSWORD. When they are absent the
        // archive is built unsigned, so verify the signature before publishing.
    }

    publishing {
        token = providers.environmentVariable("PLUGIN_TOKEN")
    }
}

tasks {
    test {
        useJUnitPlatform()
    }

    processResources {
        // Local adapter smoke tests create __pycache__ next to the script; never ship it.
        exclude("dap/__pycache__/**", "**/*.pyc")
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

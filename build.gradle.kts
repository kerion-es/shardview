import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.models.ProductRelease

plugins {
    id("org.jetbrains.kotlin.jvm") version "2.2.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
    id("dev.detekt") version "2.0.0-alpha.8"
    id("org.jlleitschuh.gradle.ktlint") version "14.0.1"
}

group = "dev.kerion"
version = "0.1.0"

kotlin {
    jvmToolchain(21)
    compilerOptions {
        // Otherwise every platform interface method gets a bridge in our classes, and the verifier
        // reports the internal and deprecated ones (ToolWindowFactory.manage) as used by the plugin.
        jvmDefault = org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY
    }
}

repositories {
    // See settings.gradle.kts.
    maven("https://maven-central.storage-download.googleapis.com/maven2/")
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

// The oldest IDE the plugin supports (gradle.properties); it is also the one the tests run against.
val ideVersion = providers.gradleProperty("shardview.ideVersion").get()

// An already unpacked copy of that IDE, so the build does not keep a second one in the Gradle cache.
val ideDir = providers.gradleProperty("shardview.ideDir")

dependencies {
    intellijPlatform {
        if (ideDir.isPresent) local(ideDir) else intellijIdeaCommunity(ideVersion)
        bundledPlugin("com.intellij.mcpServer")
        testFramework(TestFrameworkType.Platform)
        pluginVerifier()
    }
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.opentest4j:opentest4j:1.3.0")
}

intellijPlatform {
    // Indexing settings starts a whole IDE; the settings page is small enough to find without it.
    buildSearchableOptions = false
    pluginConfiguration {
        ideaVersion {
            // 2025.2 GA: the first build whose bundled MCP server has the mcpToolset extension point.
            sinceBuild = "252.23892"
            untilBuild = provider { null }
        }
    }
    pluginVerification {
        ides {
            // CI checks one more IDE per job: "latest" or a TYPE-VERSION such as IU-2025.3.6.3.
            when (val ide = providers.gradleProperty("shardview.verifyIde").orNull) {
                null, "current" -> current()
                "latest" ->
                    latest {
                        types = listOf(IntelliJPlatformType.IntellijIdea)
                        channels = listOf(ProductRelease.Channel.RELEASE)
                    }
                else -> create(ide.substringBefore('-'), ide.substringAfter('-'))
            }
        }
    }
    signing {
        certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
        privateKey = providers.environmentVariable("PRIVATE_KEY")
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }
    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN")
    }
}

val engineUrl = providers.environmentVariable("SHARDVIEW_ENGINE_URL")

tasks.test {
    maxHeapSize = "1536m"
    // Engine tests need a live Elasticsearch or OpenSearch; bin/check starts one and runs them per engine.
    inputs.property("engineUrl", engineUrl.orElse(""))
    if (!engineUrl.isPresent) exclude("**/engine/**")
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    config.setFrom(files("detekt.yml"))
}

ktlint {
    version.set("1.5.0")
}

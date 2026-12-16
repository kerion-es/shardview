// Maven Central answers 429 to bursts from CI runners; Google's mirror of it does not.
pluginManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
    }
}

rootProject.name = "shardview"

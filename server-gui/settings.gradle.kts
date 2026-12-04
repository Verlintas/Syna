pluginManagement {
    repositories {
        // Google's read-only mirror of Maven Central. Listed first so Linux
        // CI runners avoid shared-runner HTTP 429 rate limits from repo1.maven.org;
        // the canonical repositories below remain as fallbacks.
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

dependencyResolutionManagement {
    repositories {
        // Same read-only Maven Central mirror as above, to avoid HTTP 429s on
        // shared CI runners. Canonical repositories below remain as fallbacks.
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
        google()
    }
}

rootProject.name = "syna-server-gui"

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

// updateDaemonJvm needs a toolchain download repository to write the daemon JVM criteria.
// Settings scripts cannot read gradle/libs.versions.toml, so the plugin version stays here.
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Upstream Android support archive for the verifier embedded in the Rust SDK.
        maven {
            url = uri("https://raw.githubusercontent.com/rustls/rustls-platform-verifier/1aa691352a5e0c215210dfc9a3c2f2078639dc91/android-release-support/maven/")
            content { includeModule("org.rustls", "rustls-platform-verifier") }
        }
    }
}

rootProject.name = "LodyAndroid"
include(":app")

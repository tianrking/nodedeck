pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "NodeDeck"

include(":core-model")
include(":core-mcap")
include(":core-ai")
include(":core-lerobot")
include(":protocol-foxglove")
include(":protocol-mavlink")
include(":protocol-zenoh")
include(":hardware-link")
include(":hardware-servo")
include(":app")

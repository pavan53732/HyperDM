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
        maven { url = uri("https://maven.mozilla.org/maven2") }
        maven { url = uri("https://dl.frostwire.com/maven"); content { includeGroup("com.frostwire") } }
    }
}

rootProject.name = "HyperDM"

include(":app")
include(":core")
include(":browser")
include(":media")
include(":downloads")
include(":storage")
include(":testing")
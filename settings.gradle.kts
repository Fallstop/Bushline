pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        exclusiveContent {
            forRepository { maven { url = uri(rootDir.resolve("build/native-maven")) } }
            filter { includeGroup("nz.bushline.native") }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "Bushline"
include(":shared", ":androidApp")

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
        google()
        mavenCentral()
    }
}

rootProject.name = "purple"

include(
    ":app",
    ":core:live",
    ":core:audio",
    ":core:vision",
    ":core:tools",
    ":core:t3",
    ":core:data",
    ":feature:sheet",
    ":feature:history",
    ":feature:settings",
    ":feature:onboarding",
    ":a11yservice",
)

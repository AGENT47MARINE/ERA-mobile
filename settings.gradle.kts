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
    }
}
rootProject.name = "era-android"

// Modules follow docs/PLAN.md §14. The rest (observe, brain, tasks, feed, imports, work, widgets)
// are added in the milestone that first needs them. m0-bench/ is a separate, throwaway Gradle project.
include(":app", ":store", ":consent", ":models", ":wallet", ":trees", ":tasks", ":feed", ":brain")

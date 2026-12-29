pluginManagement {
    repositories {
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "agent-phone"
include(":app", ":desktop", ":contracts", ":catalog", ":bridge", ":offscreen")
include(":engine-api", ":engine")
include(":mcp", ":dsh-runtime")
include(":probe-collector")
include(":engine:bcore", ":engine:black-reflection", ":engine:compiler")

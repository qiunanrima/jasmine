pluginManagement {
    includeBuild("gradle/build-logic")
    repositories {
        mavenLocal()
        google()
        mavenCentral()
        maven(url = "https://maven.aliyun.com/repository/public")
        maven(url = "https://maven.aliyun.com/repository/gradle-plugin")
        gradlePluginPortal()
        maven(url = "https://www.jitpack.io")
    }
}

dependencyResolutionManagement {
    versionCatalogs {
        create("mihonx") {
            from(files("gradle/mihon.versions.toml"))
        }
    }

    @Suppress("UnstableApiUsage")
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)

    @Suppress("UnstableApiUsage")
    repositories {
        mavenLocal()
        google()
        mavenCentral()
        maven(url = "https://maven.aliyun.com/repository/public")
        maven(url = "https://maven.aliyun.com/repository/gradle-plugin")
        maven(url = "https://www.jitpack.io")
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "Jasmine"
include(":app")
include(":baseline-profile")
include(":core-metadata")
include(":core:archive")
include(":core:common")
include(":core:metro")
include(":core:navigation")
include(":data")
include(":domain")
include(":i18n")
include(":icons:custom-material-symbols")
include(":icons:material-symbols")
include(":icons:simple-icons")
include(":presentation-core")
include(":presentation-widget")
include(":source-api")
include(":source-local")
include(":telemetry")

// Keep local sibling builds, and allow CI to check out the same sources inside its workspace.
val apiSourcesDir = file(providers.gradleProperty("apiSourcesDir").orElse("..").get())
listOf("PicACG-Api-Java", "JMComic-Api-Java", "CT-Api-Java", "Ehentai-api-Java")
    .forEach { name ->
        val sourceDir = apiSourcesDir.resolve(name)
        require(sourceDir.isDirectory) {
            "Missing API source: $sourceDir. Check out $name under $apiSourcesDir " +
                "or set -PapiSourcesDir=<directory containing the API repositories>."
        }
        includeBuild(sourceDir)
    }

// Local builds prefer the sibling project; CI's API directory contains only the
// four published repositories, so it uses the reviewed in-repository snapshot.
val fourKhdSources = apiSourcesDir.resolve("FourKHD-Api-Java")
    .takeIf { it.isDirectory }
    ?: file("api/FourKHD-Api-Java")
includeBuild(fourKhdSources)

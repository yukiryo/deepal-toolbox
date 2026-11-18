pluginManagement {
    repositories {
        google()
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        mavenCentral()
        flatDir {
            dirs(
                file("deps/shizuku"),
                file("deps/hiddenapibypass")
            )
        }
    }
}

rootProject.name = "DeepalToolbox"
include(":app")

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
        // 카카오 SDK (나에게 보내기)
        maven {
            url = java.net.URI("https://devrepo.kakao.com/nexus/content/groups/public/")
            content { includeGroup("com.kakao.sdk") }   // 카카오 저장소에는 카카오 SDK만 물어본다
        }
    }
}

rootProject.name = "HeyJarvis"
include(":app")

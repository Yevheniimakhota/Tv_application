// Набор модулей проекта.
//   core — логика без Android (поиск по трекерам, разбор раздач, клиент движка). Собирается и тестируется на любом ПК.
//   app  — само приложение для Android TV.
// Переменная окружения CORE_ONLY=1 собирает только core (удобно, когда нет Android SDK).

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        if (System.getenv("CORE_ONLY") == null) {
            google()
        }
    }
}

rootProject.name = "TorrKino"

include(":core")
if (System.getenv("CORE_ONLY") == null) {
    include(":app")
}

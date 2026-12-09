// Версии плагинов сборки. Android-плагин подключается только при полной сборке,
// чтобы модуль core можно было собрать без Android SDK (CORE_ONLY=1).
buildscript {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        if (System.getenv("CORE_ONLY") == null) {
            google()
        }
    }
    dependencies {
        val kotlinVersion = "2.2.0"
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlinVersion")
        classpath("org.jetbrains.kotlin:kotlin-serialization:$kotlinVersion")
        if (System.getenv("CORE_ONLY") == null) {
            classpath("org.jetbrains.kotlin:compose-compiler-gradle-plugin:$kotlinVersion")
            classpath("com.android.tools.build:gradle:8.11.1")
        }
    }
}

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Номер версии задаёт сборка на GitHub (номер запуска), локально — 1.
val buildNumber = (System.getenv("VERSION_CODE") ?: "1").toInt()
// Репозиторий, где приложение ищет обновления и свежие конфиги трекеров.
val updateRepo = System.getenv("GITHUB_REPOSITORY") ?: "Yevheniimakhota/Tv_application"
val releaseKeystore = file("release.jks")

android {
    namespace = "com.torrkino.tv"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.torrkino.tv"
        minSdk = 26
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
        ndk {
            // Телевизоры и приставки: 64- и 32-битный ARM
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            // Для проверки на эмуляторе (x86_64) в GitHub Actions
            if (project.hasProperty("emulator")) abiFilters += "x86_64"
        }
    }

    signingConfigs {
        create("release") {
            if (releaseKeystore.exists()) {
                storeFile = releaseKeystore
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS") ?: "torrkino"
                keyPassword = System.getenv("KEY_PASSWORD") ?: System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (releaseKeystore.exists()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            // Движок TorrServer запускается как программа из папки нативных библиотек,
            // поэтому библиотеки должны распаковываться при установке.
            useLegacyPackaging = true
            keepDebugSymbols += "**/libtorrserver.so"
        }
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/INDEX.LIST", "/META-INF/DEPENDENCIES")
        }
    }

    sourceSets {
        // Конфиги трекеров и словари из корня репозитория попадают в приложение как assets.
        getByName("main").assets.srcDir(rootProject.file("config"))
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))

    val composeBom = platform("androidx.compose:compose-bom:2025.06.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    implementation("androidx.core:core-ktx:1.15.0")
    // Встроенный браузер: отключение заголовка X-Requested-With для проверки Cloudflare
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")

    // Постеры на Главной: загрузка, уменьшение под размер карточки, кэш на диске
    implementation("io.coil-kt.coil3:coil-compose:3.2.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.2.0")

    val media3 = "1.8.0"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    // Телеканалы: потоки HLS и DASH
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    // Программное декодирование звука (DTS, TrueHD и др.), если ТВ не умеет сам
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.8.0+1")
}

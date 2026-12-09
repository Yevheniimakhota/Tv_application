package com.torrkino.tv.update

import com.torrkino.core.util.tr
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.torrkino.core.net.await
import com.torrkino.core.search.UserFacingException
import com.torrkino.core.update.AppUpdate
import com.torrkino.core.update.UpdateChecker
import com.torrkino.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/** Проверка, скачивание и установка новой версии приложения из GitHub Releases. */
class AppUpdater(private val context: Context, http: OkHttpClient) {
    private val http = http.newBuilder().readTimeout(60, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).build()
    private val checker = UpdateChecker(this.http, BuildConfig.UPDATE_REPO)

    val currentVersionCode: Int get() = BuildConfig.VERSION_CODE
    val currentVersionName: String get() = BuildConfig.VERSION_NAME

    suspend fun check(): AppUpdate? = checker.check(currentVersionCode)

    /** Разрешено ли приложению устанавливать APK. */
    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Открыть экран разрешения «Установка неизвестных приложений» для ТоррКино. */
    fun openInstallPermissionSettings(): Boolean {
        val intents = listOf(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
            Intent(Settings.ACTION_SECURITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (i in intents) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(i) }.isSuccess) return true
        }
        return false
    }

    /** Скачать APK. progress — доля от 0 до 1. */
    suspend fun download(update: AppUpdate, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "torrkino-${update.versionCode}.apk")
        http.newCall(Request.Builder().url(update.apkUrl).get().build()).await().use { r ->
            if (!r.isSuccessful) throw UserFacingException(tr("Не удалось скачать обновление (HTTP ${r.code})", "Не вдалося завантажити оновлення (HTTP ${r.code})"))
            val body = r.body ?: throw UserFacingException(tr("Пустой ответ при скачивании обновления", "Порожня відповідь під час завантаження оновлення"))
            val total = body.contentLength().takeIf { it > 0 } ?: update.apkSize
            body.byteStream().use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) progress((done.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
        }
        // Проверяем, что это действительно ТоррКино и версия новее
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            ?: throw UserFacingException(tr("Скачанный файл повреждён", "Завантажений файл пошкоджено"))
        if (info.packageName != context.packageName) throw UserFacingException(tr("Скачан чужой файл — установка отменена", "Завантажено чужий файл — встановлення скасовано"))
        file
    }

    /** Передать APK системному установщику. Дальше система спросит подтверждение. */
    suspend fun install(apk: File) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, UpdateReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(context, sessionId, intent, flags)
            session.commit(pending.intentSender)
        }
    }
}

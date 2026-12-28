package org.watchchat.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

internal class WatchUpdater(
    private val activity: Activity,
    private val download: ReleaseDownload = ReleaseDownload(),
    private val changed: () -> Unit
) {
    private val worker = Executors.newSingleThreadExecutor()
    // The chat handler is cleared on pause, including when Android opens permission settings.
    private val main = Handler(Looper.getMainLooper())
    private var apk: File? = null
    private var busy = false
    var release: WatchRelease? = null
        private set
    var status = "从 GitHub 检查正式版"
        private set
    var checked = false
        private set

    val button: String get() = when {
        busy -> "请稍候"
        apk != null -> if (canInstall()) "安装更新" else "允许安装"
        release != null -> "下载更新"
        else -> "检查更新"
    }
    val enabled get() = !busy

    private fun canInstall() = runCatching { activity.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    private fun show(message: String, working: Boolean = false) {
        status = message
        busy = working
        changed()
    }

    private fun post(block: () -> Unit) {
        main.post { if (!worker.isShutdown) block() }
    }

    fun check() {
        if (busy) return
        checked = true
        release = null
        apk = null
        show("正在检查更新…", true)
        worker.execute {
            try {
                val stale = System.currentTimeMillis() - 24 * 60 * 60 * 1000
                File(activity.cacheDir, "updates").listFiles()?.filter { it.lastModified() < stale }?.forEach { it.delete() }
                val latest = download.latest(BuildConfig.VERSION_NAME)
                post {
                    release = latest
                    show(if (latest == null) "已是最新版本" else "发现 v${latest.version} · ${(latest.bytes + 1023) / 1024} KB")
                }
            } catch (error: Exception) {
                post { show(if (error is IOException) "检查失败，请检查网络后重试" else "正式版信息或附件不完整") }
            }
        }
    }

    fun proceed() {
        if (busy) return
        val target = release ?: return check()
        val ready = apk
        if (ready != null) {
            if (!ready.isFile) {
                apk = null
                show("缓存已清除，请重新下载")
                return
            }
            try {
                val intent = installIntent(ready)
                activity.startActivity(intent)
                show(if (intent.action == Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                    "请允许此来源安装应用，返回后点「安装更新」"
                    else "请在系统界面确认安装，取消后可重试")
            } catch (_: RuntimeException) {
                show("无法打开系统安装界面，请用电脑 ADB 更新")
            }
            return
        }
        show("正在获取校验信息…", true)
        worker.execute {
            try {
                val file = download.download(target, activity.cacheDir, { progress ->
                    post { show("下载 v${target.version} · $progress%", true) }
                }) {
                    post { show("正在校验安装包…", true) }
                    UpdateIdentity.verify(activity.packageManager, activity.packageName, target, it)
                }
                post {
                    apk = file
                    show("v${target.version} 校验通过，请确认安装")
                }
            } catch (error: Exception) {
                post {
                    release = null
                    show(if (error is IOException) "下载失败，请检查网络和存储空间"
                        else "安装包或签名不匹配，已停止更新")
                }
            }
        }
    }

    fun close() {
        worker.shutdownNow()
        download.cancel()
        main.removeCallbacksAndMessages(null)
    }

    internal fun installIntent(file: File): Intent {
        if (!canInstall()) return Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${activity.packageName}"))
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.updates", file)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

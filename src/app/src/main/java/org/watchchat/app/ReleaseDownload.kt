package org.watchchat.app

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal class ReleaseDownload(private val http: OkHttpClient = OkHttpClient.Builder()
    .followRedirects(false).retryOnConnectionFailure(false)
    .callTimeout(2, TimeUnit.MINUTES).build()) {

    fun cancel() = http.dispatcher.cancelAll()

    private fun <T> fetch(url: String, read: (ResponseBody) -> T): T {
        var target = url.toHttpUrl()
        val metadata = url == ReleaseUpdates.endpoint
        repeat(4) {
            val request = Request.Builder().url(target).header("User-Agent", "WatchChat-Updater").build()
            val call = http.newCall(request)
            if (metadata) call.timeout().timeout(8, TimeUnit.SECONDS)
            call.execute().use { response ->
                if (response.code == 200) return read(requireNotNull(response.body))
                if (metadata || !response.isRedirect) throw java.io.IOException("HTTP ${response.code}")
                val next = requireNotNull(target.resolve(response.header("Location").orEmpty()))
                require(next.isHttps && next.port == 443 && next.username.isEmpty() && next.password.isEmpty())
                require(next.host in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com",
                    "github-releases.githubusercontent.com"))
                target = next
            }
        }
        throw java.io.IOException("Too many redirects")
    }

    private fun text(url: String, limit: Long) = fetch(url) {
        val source = it.source()
        require(!source.request(limit + 1))
        source.readUtf8()
    }

    fun latest(installed: String) =
        ReleaseUpdates.parse(JSONObject(text(ReleaseUpdates.endpoint, 256 * 1024L)), installed)

    fun download(release: WatchRelease, cache: File, progress: (Int) -> Unit, verify: (File) -> Unit): File {
        val expected = ReleaseUpdates.checksum(text(release.baseUrl + "SHA256SUMS", 16384), release.fileName)
        val directory = File(cache, "updates")
        check(directory.isDirectory || directory.mkdirs())
        val file = File.createTempFile("watchchat-", ".apk", directory)
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            fetch(release.baseUrl + release.fileName) { body ->
                require(body.contentLength() in listOf(-1L, release.bytes))
                val input = body.byteStream()
                val buffer = ByteArray(32768)
                var total = 0L
                var last = -1
                file.outputStream().buffered().use { output ->
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= release.bytes)
                        output.write(buffer, 0, count)
                        hash.update(buffer, 0, count)
                        val percent = (total * 100 / release.bytes).toInt()
                        if (percent != last) progress(percent)
                        last = percent
                    }
                }
                require(total == release.bytes && hash.digest().toByteString().hex() == expected)
            }
            verify(file)
            return file
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }
}

internal object UpdateIdentity {
    fun verify(manager: PackageManager, packageName: String, release: WatchRelease, file: File) {
        val installed = manager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val apk = requireNotNull(manager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES))
        require(matches(installed, apk, release.version, BuildConfig.APK_SIGNER_SHA256))
    }

    fun matches(installed: PackageInfo, apk: PackageInfo, version: String, signer: String): Boolean {
        fun certificate(info: PackageInfo) = info.signingInfo?.apkContentsSigners?.singleOrNull()
            ?.toByteArray()?.toByteString()?.sha256()?.hex()
        return installed.packageName == "org.watchchat.app" && apk.packageName == installed.packageName &&
            apk.versionName == version && apk.longVersionCode > installed.longVersionCode &&
            (apk.applicationInfo?.minSdkVersion ?: return false) <= Build.VERSION.SDK_INT &&
            certificate(installed) == signer && certificate(apk) == signer
    }
}

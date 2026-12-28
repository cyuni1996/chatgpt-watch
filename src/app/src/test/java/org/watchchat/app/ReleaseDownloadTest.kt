package org.watchchat.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[30])
class ReleaseDownloadTest {
    @get:Rule val temp = TemporaryFolder()
    private val payload = "sample"
    private val release = WatchRelease("1.0.0", payload.length.toLong())
    private val digest = payload.encodeUtf8().sha256().hex()
    private val sums = "$digest  ${release.fileName}\n"

    private fun metadata(): JSONObject {
        fun asset(name: String, size: Long) = JSONObject().put("name", name).put("size", size)
            .put("browser_download_url", release.baseUrl + name)
        return JSONObject().put("tag_name", "v1.0.0").put("draft", false).put("prerelease", false)
            .put("assets", JSONArray().put(asset(release.fileName, release.bytes)).put(asset("SHA256SUMS", 128)))
    }

    @Test fun requiresUniqueOfficialAssetsForANewerStableVersion() {
        assertEquals(release, ReleaseUpdates.parse(metadata(), "0.14.1"))
        assertNull(ReleaseUpdates.parse(metadata(), "1.0.0"))
        fun rejects(edit: (JSONArray) -> Unit) {
            val json = metadata()
            edit(json.getJSONArray("assets"))
            assertThrows(Exception::class.java) { ReleaseUpdates.parse(json, "0.14.1") }
        }
        rejects { it.remove(1) }
        rejects { it.put(it.get(0)) }
        rejects { it.getJSONObject(0).put("size", ReleaseUpdates.MAX_APK_BYTES + 1) }
        rejects { it.getJSONObject(1).put("browser_download_url", "https://example.org/SHA256SUMS") }
        assertEquals(digest, ReleaseUpdates.checksum("$digest  archive.zip\r\n$sums", release.fileName))
        assertThrows(Exception::class.java) { ReleaseUpdates.checksum(sums + sums, release.fileName) }
    }

    private fun transport(
        bytes: String = payload, redirect: String = "https://release-assets.githubusercontent.com/test",
        interrupted: Boolean = false
    ) = ReleaseDownload(OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
        val request = chain.request()
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("test").code(200)
        val result = when (request.url.toString()) {
            ReleaseUpdates.endpoint -> metadata().toString()
            release.baseUrl + "SHA256SUMS" -> sums
            release.baseUrl + release.fileName -> {
                response.code(302).header("Location", redirect)
                ""
            }
            "https://release-assets.githubusercontent.com/test" -> {
                if (interrupted) throw IOException("interrupted")
                bytes
            }
            else -> error("Unexpected network destination")
        }
        response.body(result.toResponseBody()).build()
    }.build())

    @Test fun streamsAndVerifiesBeforeHandingOff() {
        val downloader = transport()
        assertEquals(release, downloader.latest("0.14.1"))
        var progress = 0
        var verified = false
        val file = downloader.download(release, temp.root, { progress = it }) {
            assertEquals(100, progress)
            assertEquals(payload, it.readText())
            verified = true
        }
        assertTrue(verified)
        assertEquals(temp.root.resolve("updates"), file.parentFile)
    }

    @Test fun rejectsBadDownloadsAndCleansUpIncludingOnPackageFailure() {
        for (downloader in listOf(transport("tamper"), transport("tiny"), transport("too big"),
            transport(redirect = "http://release-assets.githubusercontent.com/test"),
            transport(redirect = "https://example.org/file"), transport(interrupted = true))) {
            assertThrows(Exception::class.java) {
                downloader.download(release, temp.root, {}) { fail("Invalid data reached package verification") }
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            transport().download(release, temp.root, {}) { throw IllegalArgumentException("wrong package") }
        }
        assertTrue(temp.root.resolve("updates").listFiles()!!.isEmpty())
    }

    @Test fun acceptsOnlyCompatibleSameChannelUpgrades() {
        fun info(code: Long, cert: String = payload) = PackageInfo().apply {
            packageName = "org.watchchat.app"
            versionName = release.version
            longVersionCode = code
            applicationInfo = ApplicationInfo().apply { minSdkVersion = 30 }
            signingInfo = SigningInfo().also { shadowOf(it).setSignatures(arrayOf(Signature(cert.toByteArray()))) }
        }
        fun matches(apk: PackageInfo, current: PackageInfo = info(60)) =
            UpdateIdentity.matches(current, apk, release.version, digest)
        assertTrue(matches(info(61)))
        assertFalse(matches(info(61, "other")))
        assertFalse(matches(info(61), info(60, "debug")))
        assertFalse(matches(info(61).apply { signingInfo = null }))
        assertFalse(matches(info(61).apply { packageName = "org.example" }))
        assertFalse(matches(info(61).apply { versionName = "2.0.0" }))
        assertFalse(matches(info(61).apply { applicationInfo!!.minSdkVersion = 31 }))
        assertFalse(matches(info(60)))
        assertFalse(matches(info(59)))
    }
}

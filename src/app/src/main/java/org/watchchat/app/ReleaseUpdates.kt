package org.watchchat.app

import org.json.JSONObject

internal data class WatchRelease(val version: String, val bytes: Long) {
    val fileName = "chatgpt-watch-$version.apk"
    val baseUrl = "${BuildConfig.WATCHCHAT_REPOSITORY}/releases/download/v$version/"
}

internal object ReleaseUpdates {
    val endpoint = "https://api.github.com/repos/${BuildConfig.WATCHCHAT_REPOSITORY.removePrefix("https://github.com/")}/releases/latest"
    const val MAX_APK_BYTES = 64L * 1024 * 1024
    private val versionPattern = Regex("v?(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)")

    fun parse(release: JSONObject, installed: String): WatchRelease? {
        require(!release.getBoolean("draft") && !release.getBoolean("prerelease"))
        val tag = release.getString("tag_name")
        require(tag.startsWith("v") && versionParts(tag) != null && versionParts(installed) != null)
        val version = newerVersion(release, installed) ?: return null
        val assets = release.getJSONArray("assets")
        val expected = WatchRelease(version, 0)
        fun size(name: String): Long {
            val asset = (0 until assets.length()).map { assets.getJSONObject(it) }
                .single { it.getString("name") == name }
            require(asset.getString("browser_download_url") == expected.baseUrl + name)
            return asset.getLong("size")
        }
        require(size("SHA256SUMS") in 1..16384L)
        val bytes = size(expected.fileName)
        require(bytes in 1..MAX_APK_BYTES)
        return expected.copy(bytes = bytes)
    }

    fun checksum(sums: String, name: String): String {
        val entry = Regex("([a-fA-F0-9]{64}) [ *]${Regex.escape(name)}")
        return sums.lineSequence().mapNotNull { entry.matchEntire(it)?.groupValues?.get(1) }.single().lowercase()
    }

    fun newerVersion(release: JSONObject, installed: String): String? {
        if (release.optBoolean("draft") || release.optBoolean("prerelease")) return null
        val current = versionParts(installed) ?: return null
        val latest = versionParts(release.optString("tag_name")) ?: return null
        val difference = latest.indices.firstOrNull { latest[it] != current[it] } ?: return null
        return latest.joinToString(".").takeIf { latest[difference] > current[difference] }
    }

    private fun versionParts(value: String): List<Int>? {
        val match = versionPattern.matchEntire(value) ?: return null
        return match.groupValues.drop(1).map { it.toIntOrNull() ?: return null }
    }
}

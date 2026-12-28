package org.watchchat.app

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import org.json.JSONObject
import java.io.FileNotFoundException
import java.util.concurrent.Executors

internal class DesktopInternetSetup(
    val requestId: String,
    val url: String,
    val computerId: String,
    val computerName: String,
    val pin: String,
    val code: String,
    private val expiresAt: Long,
) {
    fun expired() = SystemClock.elapsedRealtime() >= expiresAt

    companion object {
        fun parse(text: String): DesktopInternetSetup {
            val data = JSONObject(text)
            val requestId = data.getString("requestId")
            val id = data.getString("computerId")
            val pin = data.getString("pin")
            val name = data.getString("computerName").trim().take(40)
            require(requestId.matches(Regex("[a-f0-9]{32}")) && id.matches(Regex("[A-Za-z0-9_-]{1,100}")) &&
                pin.matches(Regex("[a-f0-9]{64}")) && name.isNotEmpty())
            return DesktopInternetSetup(requestId, ConnectionAddress.internetUrl(data.getString("url")),
                id, name, pin, ConnectionAddress.internetCode(data.getString("code")),
                SystemClock.elapsedRealtime() + 180_000)
        }
    }
}

/** Receives one-time setup data from the selected ADB device's stdin. */
class InternetSetupProvider : ContentProvider() {
    companion object {
        private const val SHELL_UID = 2000
        private const val MAX_PAYLOAD = 2048
        private var pending: DesktopInternetSetup? = null

        @Synchronized
        private fun store(setup: DesktopInternetSetup) {
            pending = setup
        }

        @Synchronized
        internal fun take(requestId: String?, consume: Boolean = true): DesktopInternetSetup? {
            val setup = pending ?: return null
            if (setup.expired()) {
                pending = null
                return null
            }
            if (setup.requestId != requestId) return null
            if (consume) pending = null
            return setup
        }
    }

    private val reader = Executors.newSingleThreadExecutor()

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        enforceShell()
        if (uri.path != "/internet" || mode !in setOf("w", "wt")) throw FileNotFoundException()
        val (read, write) = ParcelFileDescriptor.createPipe()
        reader.execute {
            runCatching {
                ParcelFileDescriptor.AutoCloseInputStream(read).use { input ->
                    val buffer = ByteArray(MAX_PAYLOAD + 1)
                    var size = 0
                    while (size < buffer.size) {
                        val count = input.read(buffer, size, buffer.size - size)
                        if (count < 0) break
                        size += count
                    }
                    require(size in 1..MAX_PAYLOAD)
                    store(DesktopInternetSetup.parse(String(buffer, 0, size, Charsets.UTF_8)))
                }
            }
        }
        return write
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        enforceShell()
        require(method == "ready")
        return Bundle().apply { putBoolean("ready", take(arg, consume = false) != null) }
    }

    private fun enforceShell() {
        if (Binder.getCallingUid() != SHELL_UID) throw SecurityException("ADB setup only")
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
}

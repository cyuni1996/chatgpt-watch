package org.watchchat.app

import org.json.JSONObject
import java.net.URL
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

class BridgeClient(
    val url: String, private val token: String, pin: String,
    private val callFactory: Call.Factory? = null
) {
    class HttpError(val status: Int, message: String) : IllegalStateException(message)

    companion object {
        internal const val SPEECH_PCM = "audio/pcm"
        private const val MAX_IMAGE_BYTES = 8L * 1024 * 1024
        private val publicImageHttp by lazy {
            OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS)
                .followRedirects(false).followSslRedirects(false).build()
        }

        // First-use certificate probe. The handshake sends no HTTP or credentials.
        // Subsequent requests require this exact certificate and a locally approved token.
        fun probeLanCertificate(url: String): String {
            val endpoint = URL(url)
            val probeTrust = object : X509TrustManager {
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
                    throw java.security.cert.CertificateException("不支持客户端证书")
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                    (chain.firstOrNull() ?: throw java.security.cert.CertificateException("缺少电脑证书")).checkValidity()
                }
            }
            val probe = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<TrustManager>(probeTrust), null)
            }
            val host = endpoint.host.removeSurrounding("[", "]")
            val port = endpoint.port.takeIf { it > 0 } ?: endpoint.defaultPort
            return Socket().use { socket ->
                socket.connect(InetSocketAddress(host,port),5000)
                (probe.socketFactory.createSocket(socket,host,port,true) as SSLSocket).use { tls ->
                    tls.soTimeout = 5000
                    tls.startHandshake()
                    certificateFingerprint(tls.session.peerCertificates.first().encoded)
                }
            }
        }

        private fun certificateFingerprint(encoded: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(encoded).joinToString("") { "%02x".format(it) }
    }
    private val requestLock = Any()
    private var foreground = true
    private val requests = mutableSetOf<Call>()

    fun setForeground(value: Boolean) {
        val pending=synchronized(requestLock) {
            if(foreground==value)return
            foreground = value
            if(value)return
            requests.toList()
        }
        if(pending.isEmpty() && http.connectionPool.connectionCount()==0)return
        // Android's TLS close can write close_notify. Both cancellation and idle
        // socket eviction must therefore run off the Activity/lifecycle thread.
        Thread({
            pending.forEach { it.cancel() }
            val stillPaused=synchronized(requestLock) { !foreground }
            if(stillPaused)http.connectionPool.evictAll()
        },"bridge-cleanup").apply { isDaemon=true; start() }
    }
    private val expected = pin.lowercase()
    private val endpoint = url.toHttpUrl()
    init {
        require(endpoint.isHttps) { "连接地址必须使用 https" }
        require(expected.matches(Regex("[0-9a-f]{64}"))) { "证书指纹应为64位" }
    }
    private val trustManager = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw java.security.cert.CertificateException("不支持客户端证书")
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (chain.isEmpty()) throw java.security.cert.CertificateException("缺少电脑证书")
                chain[0].checkValidity()
                val actual = certificateFingerprint(chain[0].encoded)
                if (!MessageDigest.isEqual(actual.toByteArray(), expected.toByteArray())) {
                    throw java.security.cert.CertificateException("电脑证书不匹配，请重新配对")
                }
            }
    }
    private val socketFactory = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
    }.socketFactory
    private val http = OkHttpClient.Builder()
        .sslSocketFactory(socketFactory, trustManager)
        .hostnameVerifier { hostname, _ -> hostname == endpoint.host }
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false)
        // Mutating requests must never be retried invisibly after ambiguous delivery.
        .retryOnConnectionFailure(false)
        .build()
    private val voiceHttp = http.newBuilder().readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(100, TimeUnit.SECONDS).build()
    private val speechStreamHttp by lazy { voiceHttp.newBuilder().callTimeout(0, TimeUnit.SECONDS).build() }
    private val watchWaitHttp by lazy {
        http.newBuilder().readTimeout(33, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS).build()
    }



    fun bytes(path: String, payload: ByteArray? = null, type: String = "application/json"): ByteArray {
        val request = Request.Builder().url(url.trimEnd('/') + path)
            .header("Authorization", "Bearer $token").apply {
                if (payload != null) post(payload.toRequestBody(type.toMediaType()))
            }.build()
        val transport = callFactory ?: when (path) {
            "/api/speak", "/api/transcribe" -> voiceHttp
            "/api/watch/next" -> watchWaitHttp
            else -> http
        }
        return exchange(request, transport)
    }

    internal fun speak(payload: JSONObject, playback: SpeechPlayback, desktop: Boolean = false): ByteArray? {
        if (desktop) {
            val id = java.util.UUID.randomUUID().toString()
            payload.put("desktopPlaybackId", id)
            playback.onCancel {
                val stop = Request.Builder().url(url.trimEnd('/') + "/api/speech/stop")
                    .header("Authorization", "Bearer $token")
                    .post(JSONObject().put("id", id).toString().toRequestBody("application/json".toMediaType()))
                    .build()
                runCatching { (callFactory ?: http).newCall(stop).execute().close() }
            }
        }
        val request = Request.Builder().url(url.trimEnd('/') + "/api/speak")
            .header("Authorization", "Bearer $token")
            .header("Accept", SPEECH_PCM)
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val call = (callFactory ?: speechStreamHttp).newCall(request)
        playback.attach(call)
        return try {
            consume(call) { body ->
                val audio = body ?: throw java.io.IOException("电脑没有返回朗读音频")
                val type = audio.contentType()
                if (type?.type == "audio" && type.subtype == "pcm") {
                    if (type.parameter("rate") != SpeechPlayback.SAMPLE_RATE.toString() || type.parameter("channels") != "1") {
                        throw java.io.IOException("电脑返回的朗读格式不受支持")
                    }
                    playback.play(audio.byteStream())
                    null
                } else {
                    audio.bytes()
                }
            }
        } finally {
            playback.detach()
        }
    }

    fun chatImage(sessionId: String, messageId: String, imageId: String, remoteUrl: String): ByteArray {
        if (remoteUrl.isNotEmpty()) {
            val target = remoteUrl.toHttpUrlOrNull()
            require(target != null && target.isHttps && target.username.isEmpty() && target.password.isEmpty()) {
                "图片链接无效"
            }
            // External hosts get a regular TLS request without the pairing token.
            return exchange(Request.Builder().url(target).build(), callFactory ?: publicImageHttp, MAX_IMAGE_BYTES)
        }
        val target = endpoint.newBuilder().addPathSegments("api/chat/image")
            .addQueryParameter("sessionId", sessionId)
            .addQueryParameter("messageId", messageId)
            .addQueryParameter("imageId", imageId)
            .build()
        val request = Request.Builder().url(target).header("Authorization", "Bearer $token").build()
        return exchange(request, callFactory ?: http, MAX_IMAGE_BYTES)
    }

    private fun exchange(request: Request, transport: Call.Factory, limit: Long? = null): ByteArray =
        consume(transport.newCall(request)) { body ->
            if (body == null) byteArrayOf()
            else if (limit == null) body.bytes()
            else {
                val source = body.source()
                require(body.contentLength() <= limit && !source.request(limit + 1)) { "图片超过 8 MB" }
                source.readByteArray()
            }
        }

    private fun <T> consume(call: Call, receive: (ResponseBody?) -> T): T {
        synchronized(requestLock) {
            if (!foreground || Thread.currentThread().isInterrupted) {
                call.cancel()
                throw java.io.InterruptedIOException("应用已离开前台")
            }
            requests.add(call)
        }
        try {
            return call.execute().use { response ->
                if (!response.isSuccessful) {
                    val raw = response.peekBody(8192).string()
                    val message = runCatching { JSONObject(raw).optString("error", raw) }.getOrDefault(raw)
                    throw HttpError(response.code, message.take(250).ifEmpty { "电脑返回错误 ${response.code}" })
                }
                receive(response.body)
            }
        } finally { synchronized(requestLock) { requests.remove(call) } }
    }

    fun json(path: String, payload: JSONObject? = null): JSONObject =
        JSONObject(bytes(path, payload?.toString()?.toByteArray(Charsets.UTF_8)).toString(Charsets.UTF_8))
}

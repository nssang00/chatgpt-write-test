package io.valdash.loginprobe

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class StoreFailure(val category: String, val status: Int = 0,
    val namedHeaders: List<String> = emptyList(),
    val errorShape: String = "NOT_INSPECTED",
    val messagePresent: Boolean = false) : Exception(category) {
    // Do not reuse a session after an explicit authorization or header rejection.
    fun endsSession(): Boolean = status == 401 || status == 403 ||
        (status == 400 && category == "HTTP_ERROR/INVALID_HEADERS")
}

internal class TransportResponse(val status: Int, val body: String, val truncated: Boolean = false)

/** Request-specific headers only; no shared credentials, cookie jar or logging. */
internal class JsonHttpTransport(private val debug: DebugTrace? = null, private val allowEndpoint: (okhttp3.HttpUrl) -> Boolean) {
    private class RequestHeaders(val values: Map<String, String>)
    private class SingleAttempt {
        val started = AtomicBoolean(false)
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .addInterceptor { chain ->
            val original = chain.request()
            val builder = original.newBuilder()
            original.tag(RequestHeaders::class.java)?.values?.forEach { (name, value) ->
                builder.header(name, value)
            }
            chain.proceed(builder.build())
        }
        .addNetworkInterceptor { chain ->
            val attempt = chain.request().tag(SingleAttempt::class.java)
            if (attempt == null || !attempt.started.compareAndSet(false, true)) {
                throw IOException("Automatic repeat disabled")
            }
            debug?.request(chain.request())
            chain.proceed(chain.request())
        }
        .build()

    fun exchange(endpoint: String, method: String, headers: Map<String, String>): TransportResponse {
        val builder = Request.Builder().url(endpoint)
        val url = builder.build().url
        if (!allowEndpoint(url)) throw StoreFailure("UNEXPECTED_HOST")
        builder.tag(RequestHeaders::class.java, RequestHeaders(headers.toMap()))
        builder.tag(SingleAttempt::class.java, SingleAttempt())
        when (method) {
            "GET" -> builder.get()
            "POST" -> builder.post(byteArrayOf(0x7b, 0x7d).toRequestBody("application/json".toMediaType()))
            else -> throw StoreFailure("UNSUPPORTED_METHOD")
        }
        val startedAt = System.nanoTime()
        return client.newCall(builder.build()).execute().use { response ->
            val body = response.body
            var truncated = false
            val content = if (response.isSuccessful) {
                body?.string().orEmpty()
            } else {
                // Only a bounded error sample, never logged or persisted.
                body?.charStream()?.use { reader ->
                    val result = StringBuilder()
                    val buf = CharArray(512)
                    while (result.length < 16385) {
                        val count = reader.read(buf, 0, minOf(buf.size, 16385 - result.length))
                        if (count <= 0) break
                        result.append(buf, 0, count)
                    }
                    truncated = result.length > 16384
                    result.take(16384).toString()
                }.orEmpty()
            }
            debug?.response(url, response.code, response.protocol.toString(), response.handshake?.tlsVersion?.name,
                (System.nanoTime() - startedAt) / 1_000_000L, content.length, truncated)
            TransportResponse(response.code, content, truncated)
        }
    }
}

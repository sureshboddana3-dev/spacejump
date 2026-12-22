// Changed for the private build of SpaceJump (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.model

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The one way out of this app. Every HTTP client is built here, and every request passes
 * [HostGuard] before it is sent, so a request to any other host, or one carrying an image, fails
 * on the phone instead of leaving it. This is the network chokepoint for the private build.
 */
object Net {
    /** The only hosts this build may talk to: Google's model API, and Hugging Face for the speech models. */
    val ALLOWED_HOSTS = setOf("generativelanguage.googleapis.com", "huggingface.co")

    /**
     * A client that refuses everything except [ALLOWED_HOSTS]. [extraAllowed] exists only so the
     * JVM tests can point a planner at a local server; the app never passes anything.
     */
    fun client(
        connectSeconds: Long = 10,
        readSeconds: Long = 20,
        extraAllowed: Set<String> = emptySet(),
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(HostGuard(ALLOWED_HOSTS + extraAllowed))
        .connectTimeout(connectSeconds, TimeUnit.SECONDS)
        .readTimeout(readSeconds, TimeUnit.SECONDS)
        .build()
}

/** Refuses any request to a host that isn't allowed, and any request body that carries an image. */
class HostGuard(private val allowed: Set<String> = Net.ALLOWED_HOSTS) : Interceptor {
    class BlockedHost(val host: String) : IOException("Blocked: this app may not talk to $host")
    class ImageInRequest : IOException("Blocked: an image was about to be sent")

    /** True only for the hosts this build may talk to. */
    fun isAllowed(host: String): Boolean = host.lowercase() in allowed

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val host = request.url.host.lowercase()
        if (!isAllowed(host)) throw BlockedHost(host)
        if (carriesImage(request)) throw ImageInRequest()
        return chain.proceed(request)
    }

    private fun carriesImage(request: Request): Boolean {
        val body = request.body ?: return false
        if (body.isOneShot() || body.isDuplex()) return false
        val type = body.contentType()?.toString().orEmpty()
        if (type.startsWith("image/", ignoreCase = true)) return true
        val buffer = okio.Buffer()
        body.writeTo(buffer)
        return hasImagePart(buffer.readUtf8())
    }

    companion object {
        /**
         * True when a request body carries an image in any of the shapes a model API takes one:
         * an OpenAI-style image_url part, Gemini's inline_data, or a data: URL. Text that merely
         * mentions a picture doesn't match, because every marker is a JSON key or a data URL.
         */
        fun hasImagePart(body: String): Boolean {
            val markers = listOf(
                "\"image_url\"", "\"inline_data\"", "\"inlineData\"", "\"inline_data_part\"",
                "data:image/", "\"mime_type\":\"image", "\"mimeType\":\"image",
                "\"input_image\"", "\"image\":{",
            )
            return markers.any { body.contains(it, ignoreCase = true) }
        }
    }
}

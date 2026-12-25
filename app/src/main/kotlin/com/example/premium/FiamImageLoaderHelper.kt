package com.example.premium

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.Registry
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.RequestManager
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.ResourceDecoder
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.engine.Resource
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.load.resource.SimpleResource
import com.bumptech.glide.load.resource.bitmap.BitmapResource
import coil.Coil
import coil.decode.DataSource as CoilDataSource
import coil.decode.SvgDecoder
import coil.intercept.Interceptor as CoilInterceptor
import coil.request.ErrorResult as CoilErrorResult
import coil.request.ImageResult as CoilImageResult
import coil.request.SuccessResult as CoilSuccessResult
import com.caverock.androidsvg.SVG
import com.google.firebase.inappmessaging.FirebaseInAppMessaging
import com.google.firebase.inappmessaging.display.FirebaseInAppMessagingDisplay
import com.google.firebase.inappmessaging.display.internal.FiamImageLoader
import com.google.firebase.inappmessaging.display.internal.GlideErrorListener
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal object FiamImageLoaderHelper {

    private const val TAG = "FiamImageLoaderHelper"
    internal const val MAX_IMAGE_DIMENSION = 1440
    private const val MAX_DOWNLOAD_BYTES = 20 * 1024 * 1024 // 20 MB cap
    private const val MAX_HTML_SNIFF_BYTES = 256 * 1024 // 256 KB
    private const val SVG_DEFAULT_DIM = 800
    private const val USER_AGENT_CHROME =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private const val ACCEPT_IMAGES =
        "image/webp,image/png,image/jpeg,image/gif,image/avif,image/svg+xml,image/*;q=0.8,*/*;q=0.5"

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val glideUpgraded = AtomicBoolean(false)
    private val coilUpgraded = AtomicBoolean(false)
    private val delayedInstallScheduled = AtomicBoolean(false)

    @Volatile
    private var cachedImageLoaderField: Field? = null

    @Volatile
    private var cachedRequestManagerField: Field? = null

    @Volatile
    private var cachedCallbackImageViewField: Field? = null

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    @JvmStatic
    fun install(context: Context?) {
        val appCtx = context?.applicationContext ?: return
        installGlideUpgrade(appCtx)
        ensureFiamCollectionAndLoader(appCtx)
        // Upgrade Coil right after MainActivity.onCreate calls Coil.setImageLoader(factory)
        // so we avoid creating and immediately discarding a duplicate ImageLoader + MemoryCache.
        mainHandler.post {
            installCoilUpgrade(appCtx)
            ensureFiamCollectionAndLoader(appCtx)
        }
        if (delayedInstallScheduled.compareAndSet(false, true)) {
            mainHandler.postDelayed({ ensureFiamCollectionAndLoader(appCtx) }, 650L)
            mainHandler.postDelayed({ ensureFiamCollectionAndLoader(appCtx) }, 1300L)
            mainHandler.postDelayed({ ensureFiamCollectionAndLoader(appCtx) }, 2500L)
        }
    }

    @JvmStatic
    fun installCoilUpgrade(context: Context?) {
        val appCtx = context?.applicationContext ?: return
        if (!coilUpgraded.compareAndSet(false, true)) return
        try {
            val currentLoader = Coil.imageLoader(appCtx)
            val upgraded = currentLoader.newBuilder()
                .components {
                    add(SvgDecoder.Factory())
                    add(ResilientCoilInterceptor(appCtx))
                }
                .build()
            Coil.setImageLoader(upgraded)
            Log.d(TAG, "Upgraded Coil ImageLoader with SvgDecoder & resilient fallback")
        } catch (t: Throwable) {
            coilUpgraded.set(false)
            Log.w(TAG, "Failed to upgrade Coil ImageLoader: ${t.message}")
        }
    }

    private fun ensureFiamCollectionAndLoader(appCtx: Context) {
        try {
            val fiam = FirebaseInAppMessaging.getInstance()
            if (fiam.isAutomaticDataCollectionEnabled) {
                fiam.isAutomaticDataCollectionEnabled = false
            }
        } catch (_: Throwable) {
        }
        installFiamLoaderNow(appCtx)
    }

    private fun installGlideUpgrade(appCtx: Context) {
        if (!glideUpgraded.compareAndSet(false, true)) return
        try {
            val glide = Glide.get(appCtx)
            val registry = glide.registry
            registry.replace(
                GlideUrl::class.java,
                InputStream::class.java,
                ResilientGlideUrlLoaderFactory()
            )
            registry.prepend(
                Registry.BUCKET_BITMAP,
                InputStream::class.java,
                Bitmap::class.java,
                ResilientGlideBitmapDecoder(appCtx, glide.bitmapPool)
            )
            registry.prepend(
                Registry.BUCKET_BITMAP_DRAWABLE,
                InputStream::class.java,
                Drawable::class.java,
                ResilientGlideSvgDecoder(appCtx)
            )
            Log.d(TAG, "Upgraded Glide registry with ResilientGlideUrlLoader & safe decoders")
        } catch (t: Throwable) {
            glideUpgraded.set(false)
            Log.w(TAG, "Failed to upgrade Glide registry: ${t.message}")
        }
    }

    private fun installFiamLoaderNow(appCtx: Context) {
        try {
            val display = FirebaseInAppMessagingDisplay.getInstance() ?: return
            val imageLoaderField = cachedImageLoaderField ?: FirebaseInAppMessagingDisplay::class.java
                .getDeclaredField("imageLoader")
                .apply { isAccessible = true }
                .also { cachedImageLoaderField = it }

            val current = imageLoaderField.get(display)
            if (current is ResilientFiamImageLoader) {
                return
            }
            if (current is FiamImageLoader) {
                val requestManagerField = cachedRequestManagerField ?: FiamImageLoader::class.java
                    .getDeclaredField("requestManager")
                    .apply { isAccessible = true }
                    .also { cachedRequestManagerField = it }
                val requestManager = requestManagerField.get(current) as? RequestManager ?: return
                imageLoaderField.set(display, ResilientFiamImageLoader(appCtx, requestManager))
                Log.d(TAG, "Installed ResilientFiamImageLoader on FirebaseInAppMessagingDisplay")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "installFiamLoaderNow skipped: ${t.message}")
        }
    }

    internal data class FetchedPayload(
        val bytes: ByteArray,
        val contentType: String?,
        val finalUrl: String
    )

    internal class ResilientFiamImageLoader(
        private val appContext: Context,
        private val requestManager: RequestManager
    ) : FiamImageLoader(requestManager) {

        private val activeJobsByTag = ConcurrentHashMap<String, MutableSet<Job>>()
        private val activeCallsByJob = ConcurrentHashMap<Job, Call>()

        override fun load(imageUrl: String?): FiamImageRequestCreator {
            val dummyBuilder: RequestBuilder<Drawable> = requestManager.load(imageUrl)
            return ResilientRequestCreator(
                appContext = appContext,
                loader = this,
                rawUrl = imageUrl,
                backingBuilder = dummyBuilder
            )
        }

        override fun cancelTag(view: Class<*>) {
            val tagKey = view.simpleName
            activeJobsByTag.remove(tagKey)?.forEach { job ->
                try {
                    activeCallsByJob.remove(job)?.cancel()
                } catch (_: Throwable) {
                }
                job.cancel()
            }
            try {
                super.cancelTag(view)
            } catch (_: Throwable) {
            }
        }

        internal fun registerJob(tagKey: String?, job: Job) {
            if (tagKey.isNullOrBlank()) return
            val set = activeJobsByTag.computeIfAbsent(tagKey) {
                ConcurrentHashMap.newKeySet()
            }
            set.add(job)
        }

        internal fun unregisterJob(tagKey: String?, job: Job) {
            activeCallsByJob.remove(job)
            if (!tagKey.isNullOrBlank()) {
                activeJobsByTag[tagKey]?.remove(job)
            }
        }

        internal fun trackCall(job: Job, call: Call?) {
            if (call == null) {
                activeCallsByJob.remove(job)
            } else {
                activeCallsByJob[job] = call
            }
        }

        private inner class ResilientRequestCreator(
            private val appContext: Context,
            private val loader: ResilientFiamImageLoader,
            private val rawUrl: String?,
            backingBuilder: RequestBuilder<Drawable>
        ) : FiamImageRequestCreator(backingBuilder) {

            private var tagName: String? = null
            private var errorListener: GlideErrorListener? = null

            override fun addErrorListener(errorListener: GlideErrorListener): FiamImageRequestCreator {
                this.errorListener = errorListener
                return this
            }

            override fun tag(view: Class<*>): FiamImageRequestCreator {
                this.tagName = view.simpleName
                return this
            }

            override fun placeholder(placeholderResId: Int): FiamImageRequestCreator {
                // Intentionally avoid overwriting the ImageView with placeholder drawables on failure.
                return this
            }

            override fun into(imageView: ImageView?, callback: Callback?) {
                if (callback == null) return
                val targetUrl = normalizeInitialUrl(rawUrl)
                if (targetUrl.isEmpty()) {
                    handleFailureOnMain(imageView, callback, IllegalArgumentException("Empty FIAM image URL"))
                    return
                }

                if (imageView != null) {
                    attachImageViewToCallback(callback, imageView)
                }

                val imageViewRef = WeakReference(imageView)
                val currentTag = tagName
                val jobHolder = arrayOfNulls<Job>(1)

                val job = ioScope.launch {
                    val thisJob = jobHolder[0]
                    try {
                        val payload = fetchImageBytes(
                            url = targetUrl,
                            onCallCreated = { call ->
                                if (thisJob != null) loader.trackCall(thisJob, call)
                            }
                        )
                        val drawable = decodeDrawableSafely(
                            context = appContext,
                            bytes = payload.bytes,
                            contentType = payload.contentType,
                            urlHint = payload.finalUrl
                        ) ?: throw IOException("Unsupported or corrupt image data from ${payload.finalUrl}")

                        mainHandler.post {
                            if (thisJob?.isCancelled == true) return@post
                            val view = imageViewRef.get()
                            if (isActivityFinishing(view?.context)) return@post
                            try {
                                if (view != null) {
                                    view.visibility = View.VISIBLE
                                    view.setImageDrawable(drawable)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                                        drawable is AnimatedImageDrawable
                                    ) {
                                        drawable.start()
                                    }
                                    view.requestLayout()
                                }
                                callback.onResourceReady(drawable, null)
                            } catch (t: Throwable) {
                                Log.w(TAG, "Failed delivering FIAM drawable: ${t.message}")
                                handleFailureOnMain(view, callback, Exception(t))
                            }
                        }
                    } catch (e: Exception) {
                        if (thisJob?.isCancelled == true) return@launch
                        Log.w(TAG, "FIAM image fetch failed for url=$targetUrl: ${e.message}")
                        mainHandler.post {
                            if (thisJob?.isCancelled == true) return@post
                            val view = imageViewRef.get()
                            if (isActivityFinishing(view?.context)) return@post
                            handleFailureOnMain(view, callback, e)
                        }
                    } finally {
                        if (thisJob != null) {
                            loader.unregisterJob(currentTag, thisJob)
                        }
                    }
                }
                jobHolder[0] = job
                loader.registerJob(currentTag, job)
            }

            private fun handleFailureOnMain(
                imageView: ImageView?,
                callback: Callback,
                error: Exception
            ) {
                try {
                    if (imageView != null && hasVisibleTextOrButton(imageView.rootView)) {
                        // Card / Modal / Banner: collapse empty image slot so dialog still displays cleanly.
                        imageView.setImageDrawable(null)
                        imageView.visibility = View.GONE
                        callback.onSuccess()
                    } else {
                        // Image-Only dialog: do not display an empty frame with only a close button.
                        callback.onError(error)
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "handleFailureOnMain fallback error: ${t.message}")
                }
            }
        }
    }

    private fun attachImageViewToCallback(
        callback: FiamImageLoader.Callback,
        imageView: ImageView
    ) {
        try {
            val field = cachedCallbackImageViewField ?: FiamImageLoader.Callback::class.java
                .getDeclaredField("imageView")
                .apply { isAccessible = true }
                .also { cachedCallbackImageViewField = it }
            field.set(callback, imageView)
        } catch (_: Throwable) {
        }
    }

    private fun isActivityFinishing(context: Context?): Boolean {
        var ctx = context
        while (ctx is ContextWrapper) {
            if (ctx is Activity) {
                return ctx.isFinishing || ctx.isDestroyed
            }
            ctx = ctx.baseContext
        }
        return false
    }

    private fun hasVisibleTextOrButton(root: View?): Boolean {
        if (root == null) return false
        if (root.visibility != View.VISIBLE) return false
        if (root is TextView) {
            return !root.text.isNullOrBlank()
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                if (hasVisibleTextOrButton(root.getChildAt(i))) {
                    return true
                }
            }
        }
        return false
    }

    // -------------------------------------------------------------------------
    // URL normalization & HTML viewer unwrapping
    // -------------------------------------------------------------------------

    internal fun normalizeInitialUrl(rawUrl: String?): String {
        val cleaned = rawUrl
            ?.trim()
            ?.trim('"', '\'')
            ?.trim()
            .orEmpty()
        if (cleaned.isEmpty()) return ""

        val withScheme = if (cleaned.startsWith("//")) "https:$cleaned" else cleaned

        // Google Drive share links -> direct download endpoint
        extractGoogleDriveFileId(withScheme)?.let { fileId ->
            return "https://drive.google.com/uc?export=download&id=$fileId"
        }

        // GitHub blob -> raw.githubusercontent.com
        val githubBlobMatch = Regex(
            "^https?://github\\.com/([^/]+)/([^/]+)/blob/([^?#]+)(?:\\?.*)?$",
            RegexOption.IGNORE_CASE
        ).find(withScheme)
        if (githubBlobMatch != null) {
            val owner = githubBlobMatch.groupValues[1]
            val repo = githubBlobMatch.groupValues[2]
            val path = githubBlobMatch.groupValues[3]
            return "https://raw.githubusercontent.com/$owner/$repo/$path"
        }

        // Dropbox links -> raw=1
        if (withScheme.contains("dropbox.com/", ignoreCase = true)) {
            val httpUrl = withScheme.toHttpUrlOrNull()
            if (httpUrl != null) {
                val builder = httpUrl.newBuilder()
                if (httpUrl.queryParameter("dl") != null) {
                    builder.removeAllQueryParameters("dl")
                }
                if (httpUrl.queryParameter("raw") == null) {
                    builder.addQueryParameter("raw", "1")
                }
                return builder.build().toString()
            }
        }

        return withScheme
    }

    internal fun extractGoogleDriveFileId(url: String): String? {
        if (!url.contains("drive.google.com", ignoreCase = true)) return null
        Regex("/file/d/([a-zA-Z0-9_-]{10,})").find(url)?.let {
            return it.groupValues[1]
        }
        Regex("[?&]id=([a-zA-Z0-9_-]{10,})").find(url)?.let {
            return it.groupValues[1]
        }
        return null
    }

    internal fun extractImageUrlFromHtml(html: String, baseUrl: String): String? {
        val patterns = listOf(
            // property="og:image" content="..."
            Regex(
                """<meta[^>]+(?:property|name)\s*=\s*["'](?:og:image:secure_url|og:image|twitter:image:src|twitter:image)["'][^>]+content\s*=\s*["']([^"']+)["']""",
                RegexOption.IGNORE_CASE
            ),
            // content="..." property="og:image"
            Regex(
                """<meta[^>]+content\s*=\s*["']([^"']+)["'][^>]+(?:property|name)\s*=\s*["'](?:og:image:secure_url|og:image|twitter:image:src|twitter:image)["']""",
                RegexOption.IGNORE_CASE
            ),
            // <link rel="image_src" href="...">
            Regex(
                """<link[^>]+rel\s*=\s*["']image_src["'][^>]+href\s*=\s*["']([^"']+)["']""",
                RegexOption.IGNORE_CASE
            )
        )

        val base = baseUrl.toHttpUrlOrNull()
        for (pattern in patterns) {
            val match = pattern.find(html) ?: continue
            val rawCandidate = match.groupValues[1]
                .replace("&amp;", "&")
                .trim()
            if (rawCandidate.isEmpty() || rawCandidate.startsWith("data:", ignoreCase = true)) continue
            val resolved = if (base != null) {
                base.resolve(rawCandidate)?.toString()
            } else {
                rawCandidate
            }
            if (!resolved.isNullOrBlank()) {
                return resolved
            }
        }
        return null
    }

    private fun fetchImageBytes(
        url: String,
        onCallCreated: ((Call?) -> Unit)? = null,
        depth: Int = 0,
        visitedUrls: MutableSet<String> = HashSet()
    ): FetchedPayload {
        if (depth > 2) {
            throw IOException("Too many HTML unwrap hops for image URL")
        }
        if (!visitedUrls.add(url)) {
            throw IOException("Redirect/HTML loop detected for $url")
        }

        val response = executeGetWithRetry(url, onCallCreated)
        response.use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code} fetching $url")
            }
            val body = resp.body ?: throw IOException("Empty response body from $url")
            val contentType = resp.header("Content-Type")?.lowercase(Locale.ROOT)
            val finalUrl = resp.request.url.toString()

            val bytes = readBoundedBytes(body.byteStream(), MAX_DOWNLOAD_BYTES)
            if (bytes.isEmpty()) {
                throw IOException("Zero-byte response from $finalUrl")
            }

            if (looksLikeHtmlResponse(contentType, bytes)) {
                val htmlPreview = String(
                    bytes,
                    0,
                    minOf(bytes.size, MAX_HTML_SNIFF_BYTES),
                    Charsets.UTF_8
                )
                // Special Google Drive large/virus-warning fallback -> Googleusercontent thumbnail CDN
                val driveId = extractGoogleDriveFileId(url) ?: extractGoogleDriveFileId(finalUrl)
                if (driveId != null) {
                    val lh3Url = "https://lh3.googleusercontent.com/d/$driveId=w1600"
                    if (!visitedUrls.contains(lh3Url)) {
                        return fetchImageBytes(lh3Url, onCallCreated, depth + 1, visitedUrls)
                    }
                }
                val unwrappedUrl = extractImageUrlFromHtml(htmlPreview, finalUrl)
                if (!unwrappedUrl.isNullOrBlank()) {
                    return fetchImageBytes(unwrappedUrl, onCallCreated, depth + 1, visitedUrls)
                }
                throw IOException("URL returned HTML webpage instead of an image ($finalUrl)")
            }

            return FetchedPayload(bytes = bytes, contentType = contentType, finalUrl = finalUrl)
        }
    }

    private fun executeGetWithRetry(
        url: String,
        onCallCreated: ((Call?) -> Unit)?
    ): Response {
        val parsed = url.toHttpUrlOrNull() ?: throw IOException("Invalid URL: $url")
        val firstRequest = Request.Builder()
            .url(parsed)
            .header("User-Agent", USER_AGENT_CHROME)
            .header("Accept", ACCEPT_IMAGES)
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        val call1 = httpClient.newCall(firstRequest)
        onCallCreated?.invoke(call1)
        val resp1 = call1.execute()
        if (resp1.isSuccessful) return resp1

        val code = resp1.code
        // Retry once with clean minimal headers / origin Referer if CDN returned 403/406
        if (code == 403 || code == 406 || code == 429) {
            resp1.close()
            val retryRequest = Request.Builder()
                .url(parsed)
                .header("User-Agent", USER_AGENT_CHROME)
                .header("Accept", "*/*")
                .header("Referer", "${parsed.scheme}://${parsed.host}/")
                .build()
            val call2 = httpClient.newCall(retryRequest)
            onCallCreated?.invoke(call2)
            return call2.execute()
        }
        return resp1
    }

    private fun readBoundedBytes(stream: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream(8192)
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IOException("Image exceeds maximum allowed size (${maxBytes / (1024 * 1024)} MB)")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun looksLikeHtmlResponse(contentType: String?, bytes: ByteArray): Boolean {
        if (contentType != null &&
            (contentType.contains("text/html") || contentType.contains("application/xhtml"))
        ) {
            return true
        }
        val prefix = sniffTextPrefix(bytes, 256).lowercase(Locale.ROOT)
        return prefix.startsWith("<!doctype html") ||
            prefix.startsWith("<html") ||
            prefix.startsWith("<head")
    }

    private fun looksLikeSvg(contentType: String?, urlHint: String?, bytes: ByteArray): Boolean {
        if (contentType?.contains("image/svg+xml") == true) return true
        val lowerUrl = urlHint?.lowercase(Locale.ROOT).orEmpty()
        if (lowerUrl.contains(".svg") && (contentType == null || contentType.contains("svg") || contentType.contains("xml"))) {
            return true
        }
        val prefix = sniffTextPrefix(bytes, 512).lowercase(Locale.ROOT)
        return prefix.startsWith("<svg") ||
            (prefix.startsWith("<?xml") && prefix.contains("<svg"))
    }

    private fun looksLikeGif(bytes: ByteArray): Boolean {
        if (bytes.size < 6) return false
        return bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()
    }

    private fun looksLikeAvifOrHeif(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val ftyp = bytes[4] == 'f'.code.toByte() &&
            bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() &&
            bytes[7] == 'p'.code.toByte()
        if (!ftyp) return false
        val brand = String(bytes, 8, 4, Charsets.US_ASCII).lowercase(Locale.ROOT)
        return brand == "avif" || brand == "avis" || brand == "heic" || brand == "heix" || brand == "mif1"
    }

    private fun sniffTextPrefix(bytes: ByteArray, limit: Int): String {
        val len = minOf(bytes.size, limit)
        var start = 0
        // Skip UTF-8 BOM if present
        if (len >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            start = 3
        }
        while (start < len && bytes[start].toInt().toChar().isWhitespace()) {
            start++
        }
        return if (start < len) {
            String(bytes, start, len - start, Charsets.UTF_8)
        } else {
            ""
        }
    }

    // -------------------------------------------------------------------------
    // Safe bounded decoding & downsampling
    // -------------------------------------------------------------------------

    internal fun calculateTargetDimensions(
        srcWidth: Int,
        srcHeight: Int,
        maxDim: Int = MAX_IMAGE_DIMENSION
    ): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0 || maxDim <= 0) return 0 to 0
        if (srcWidth <= maxDim && srcHeight <= maxDim) {
            return srcWidth to srcHeight
        }
        return if (srcWidth >= srcHeight) {
            val outW = maxDim
            val outH = maxOf(1, (srcHeight.toLong() * maxDim / srcWidth).toInt())
            outW to outH
        } else {
            val outH = maxDim
            val outW = maxOf(1, (srcWidth.toLong() * maxDim / srcHeight).toInt())
            outW to outH
        }
    }

    internal fun calculateInSampleSize(
        srcWidth: Int,
        srcHeight: Int,
        maxDim: Int = MAX_IMAGE_DIMENSION
    ): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || maxDim <= 0) return 1
        var inSampleSize = 1
        while ((srcWidth / inSampleSize) > maxDim * 2 || (srcHeight / inSampleSize) > maxDim * 2) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    internal fun decodeDrawableSafely(
        context: Context,
        bytes: ByteArray,
        contentType: String?,
        urlHint: String?
    ): Drawable? {
        if (looksLikeSvg(contentType, urlHint, bytes)) {
            val svgBitmap = decodeSvgToBitmap(bytes)
            if (svgBitmap != null) {
                return BitmapDrawable(context.resources, svgBitmap)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                return ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                    val (w, h) = calculateTargetDimensions(info.size.width, info.size.height)
                    if (w > 0 && h > 0) {
                        decoder.setTargetSize(w, h)
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } catch (t: Throwable) {
                Log.w(TAG, "ImageDecoder fallback to BitmapFactory: ${t.message}")
            }
        }

        val bitmap = decodeBitmapFactorySafely(bytes) ?: return null
        return BitmapDrawable(context.resources, bitmap)
    }

    internal fun decodeBitmapSafely(
        bytes: ByteArray,
        contentType: String? = null,
        urlHint: String? = null
    ): Bitmap? {
        if (looksLikeSvg(contentType, urlHint, bytes)) {
            decodeSvgToBitmap(bytes)?.let { return it }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val (w, h) = calculateTargetDimensions(info.size.width, info.size.height)
                    if (w > 0 && h > 0) {
                        decoder.setTargetSize(w, h)
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } catch (_: Throwable) {
            }
        }
        return decodeBitmapFactorySafely(bytes)
    }

    private fun decodeSvgToBitmap(bytes: ByteArray): Bitmap? {
        return try {
            val svg = SVG.getFromInputStream(ByteArrayInputStream(bytes)) ?: return null
            val viewBox = svg.documentViewBox
            var rawW = svg.documentWidth
            var rawH = svg.documentHeight
            if ((rawW <= 0f || rawH <= 0f) && viewBox != null && viewBox.width() > 0f && viewBox.height() > 0f) {
                rawW = viewBox.width()
                rawH = viewBox.height()
            }
            if (rawW <= 0f || rawH <= 0f) {
                rawW = SVG_DEFAULT_DIM.toFloat()
                rawH = (SVG_DEFAULT_DIM * 0.75f)
            }
            val aspect = rawW / rawH
            val targetW: Int
            val targetH: Int
            if (rawW < 400f && rawH < 400f) {
                if (aspect >= 1f) {
                    targetW = SVG_DEFAULT_DIM
                    targetH = maxOf(1, (SVG_DEFAULT_DIM / aspect).toInt())
                } else {
                    targetH = SVG_DEFAULT_DIM
                    targetW = maxOf(1, (SVG_DEFAULT_DIM * aspect).toInt())
                }
            } else {
                val pair = calculateTargetDimensions(rawW.toInt(), rawH.toInt())
                targetW = maxOf(1, pair.first)
                targetH = maxOf(1, pair.second)
            }
            svg.setDocumentWidth(targetW.toFloat())
            svg.setDocumentHeight(targetH.toFloat())
            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            svg.renderToCanvas(canvas)
            bmp
        } catch (t: Throwable) {
            Log.w(TAG, "SVG decode failed: ${t.message}")
            null
        }
    }

    private fun decodeBitmapFactorySafely(bytes: ByteArray): Bitmap? {
        return try {
            val boundsOpts = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0) return null

            val sampleSize = calculateInSampleSize(srcW, srcH)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
                ?: return null

            if (decoded.width > MAX_IMAGE_DIMENSION || decoded.height > MAX_IMAGE_DIMENSION) {
                val (targetW, targetH) = calculateTargetDimensions(decoded.width, decoded.height)
                if (targetW > 0 && targetH > 0 &&
                    (targetW != decoded.width || targetH != decoded.height)
                ) {
                    val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
                    if (scaled !== decoded) {
                        decoded.recycle()
                    }
                    return scaled
                }
            }
            decoded
        } catch (t: Throwable) {
            Log.w(TAG, "BitmapFactory decode failed: ${t.message}")
            null
        }
    }

    // -------------------------------------------------------------------------
    // Glide 4.11 Registry integration (belt-and-suspenders for Glide callers)
    // -------------------------------------------------------------------------

    private class ResilientGlideUrlLoaderFactory : ModelLoaderFactory<GlideUrl, InputStream> {
        override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<GlideUrl, InputStream> {
            return ResilientGlideUrlLoader()
        }

        override fun teardown() = Unit
    }

    private class ResilientGlideUrlLoader : ModelLoader<GlideUrl, InputStream> {
        override fun buildLoadData(
            model: GlideUrl,
            width: Int,
            height: Int,
            options: Options
        ): ModelLoader.LoadData<InputStream> {
            return ModelLoader.LoadData(model, createGlideDataFetcher(model))
        }

        override fun handles(model: GlideUrl): Boolean = true
    }

    @Suppress("UNCHECKED_CAST")
    private fun createGlideDataFetcher(glideUrl: GlideUrl): DataFetcher<InputStream> {
        var cancelled = false
        var currentCall: Call? = null
        var stream: InputStream? = null

        return java.lang.reflect.Proxy.newProxyInstance(
            DataFetcher::class.java.classLoader,
            arrayOf(DataFetcher::class.java)
        ) { _, method, args ->
            when (method.name) {
                "loadData" -> {
                    val rawCallback = args?.getOrNull(1)
                    val normalized = normalizeInitialUrl(glideUrl.toStringUrl())
                    if (normalized.isEmpty()) {
                        invokeDataCallbackFailed(rawCallback, IllegalArgumentException("Empty image URL"))
                    } else {
                        try {
                            val payload = fetchImageBytes(
                                url = normalized,
                                onCallCreated = { call ->
                                    currentCall = call
                                    if (cancelled) call?.cancel()
                                }
                            )
                            if (cancelled) {
                                invokeDataCallbackFailed(rawCallback, IOException("Cancelled"))
                            } else {
                                val bais = ByteArrayInputStream(payload.bytes)
                                stream = bais
                                invokeDataCallbackReady(rawCallback, bais)
                            }
                        } catch (e: Exception) {
                            invokeDataCallbackFailed(rawCallback, e)
                        }
                    }
                    null
                }
                "cleanup" -> {
                    try {
                        stream?.close()
                    } catch (_: Throwable) {
                    }
                    stream = null
                    null
                }
                "cancel" -> {
                    cancelled = true
                    try {
                        currentCall?.cancel()
                    } catch (_: Throwable) {
                    }
                    null
                }
                "getDataClass" -> InputStream::class.java
                "getDataSource" -> DataSource.REMOTE
                else -> null
            }
        } as DataFetcher<InputStream>
    }

    private fun invokeDataCallbackReady(callbackObj: Any?, data: InputStream) {
        if (callbackObj == null) return
        try {
            val m = callbackObj.javaClass.getMethod("onDataReady", Any::class.java)
            m.invoke(callbackObj, data)
        } catch (t: Throwable) {
            try {
                val m = callbackObj.javaClass.methods.firstOrNull { it.name == "onDataReady" }
                m?.invoke(callbackObj, data)
            } catch (_: Throwable) {
            }
        }
    }

    private fun invokeDataCallbackFailed(callbackObj: Any?, e: Exception) {
        if (callbackObj == null) return
        try {
            val m = callbackObj.javaClass.getMethod("onLoadFailed", Exception::class.java)
            m.invoke(callbackObj, e)
        } catch (_: Throwable) {
        }
    }

    private class ResilientGlideBitmapDecoder(
        private val appContext: Context,
        private val bitmapPool: BitmapPool
    ) : ResourceDecoder<InputStream, Bitmap> {

        override fun handles(source: InputStream, options: Options): Boolean {
            val prefix = ByteArray(64 * 1024)
            val read = readPrefix(source, prefix)
            if (read <= 0) return false
            val slice = if (read == prefix.size) prefix else prefix.copyOf(read)
            if (looksLikeGif(slice) || looksLikeSvg(null, null, slice)) {
                return false
            }
            if (looksLikeAvifOrHeif(slice)) {
                return true
            }
            return try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(slice, 0, slice.size, bounds)
                bounds.outWidth > MAX_IMAGE_DIMENSION || bounds.outHeight > MAX_IMAGE_DIMENSION
            } catch (_: Throwable) {
                false
            }
        }

        override fun decode(
            source: InputStream,
            width: Int,
            height: Int,
            options: Options
        ): Resource<Bitmap>? {
            val bytes = readBoundedBytes(source, MAX_DOWNLOAD_BYTES)
            val bmp = decodeBitmapSafely(bytes) ?: return null
            return BitmapResource.obtain(bmp, bitmapPool)
        }
    }

    private class ResilientGlideSvgDecoder(
        private val appContext: Context
    ) : ResourceDecoder<InputStream, Drawable> {

        override fun handles(source: InputStream, options: Options): Boolean {
            val prefix = ByteArray(512)
            val read = readPrefix(source, prefix)
            if (read <= 0) return false
            val slice = if (read == prefix.size) prefix else prefix.copyOf(read)
            return looksLikeSvg(null, null, slice)
        }

        override fun decode(
            source: InputStream,
            width: Int,
            height: Int,
            options: Options
        ): Resource<Drawable>? {
            val bytes = readBoundedBytes(source, MAX_DOWNLOAD_BYTES)
            val bmp = decodeSvgToBitmap(bytes) ?: return null
            return SimpleResource(BitmapDrawable(appContext.resources, bmp))
        }
    }

    private class ResilientCoilInterceptor(
        private val appContext: Context
    ) : CoilInterceptor {
        override suspend fun intercept(chain: CoilInterceptor.Chain): CoilImageResult {
            val req = chain.request
            val rawData = req.data
            val rawUrl = when (rawData) {
                is String -> rawData
                is android.net.Uri -> rawData.toString()
                else -> null
            }

            if (rawUrl.isNullOrBlank()) {
                return chain.proceed(req)
            }

            val normalized = normalizeInitialUrl(rawUrl)
            val isHttp = normalized.startsWith("http://", ignoreCase = true) ||
                normalized.startsWith("https://", ignoreCase = true)
            if (!isHttp) {
                return chain.proceed(req)
            }

            val effectiveReq = if (normalized != rawUrl) {
                req.newBuilder().data(normalized).build()
            } else {
                req
            }

            val result = chain.proceed(effectiveReq)
            if (result !is CoilErrorResult) {
                return result
            }

            val fallbackDrawable = try {
                withContext(Dispatchers.IO) {
                    val payload = fetchImageBytes(normalized)
                    decodeDrawableSafely(
                        context = appContext,
                        bytes = payload.bytes,
                        contentType = payload.contentType,
                        urlHint = payload.finalUrl
                    )
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Coil resilient fallback failed for url=$normalized: ${t.message}")
                null
            }

            return if (fallbackDrawable != null) {
                CoilSuccessResult(
                    drawable = fallbackDrawable,
                    request = effectiveReq,
                    dataSource = CoilDataSource.NETWORK
                )
            } else {
                result
            }
        }
    }

    private fun readPrefix(stream: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val r = stream.read(buffer, total, buffer.size - total)
            if (r <= 0) break
            total += r
        }
        return total
    }
}

package me.laumss.docucraft.host

import android.os.Handler
import android.os.Looper
import com.facebook.react.bridge.Callback
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.PromiseImpl
import com.facebook.react.bridge.ReactApplicationContext
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.PluginIdentity
import me.laumss.docucraft.common.Strings

class SupernoteSdkBridge(
    internal val reactContext: ReactApplicationContext,
) {
    companion object {
        private const val TAG = "SupernoteSdkBridge"
        private const val FOREGROUND_RETRY_COUNT = 40
        private const val FOREGROUND_RETRY_MS = 1_500L
        private const val TRAIL_CACHE_RETRY_MS = 250L
        private const val TRAIL_CACHE_RETRY_COUNT = 60
        private const val PREVIEW_CACHE_RETRIES = 4
        private const val PREVIEW_ELEMENT_TIMEOUT_MS = 12_000L
        private const val ELEMENT_TIMEOUT_MS = 60_000L
        private const val HOST_API_CLASS = "com.ratta.supernote.pluginlib.api.HostCommonAPI"
        private const val HOST_CALLBACK_CLASS =
            "com.ratta.supernote.pluginlib.callback.RequestHostCallback"
    }

    private data class ElementJob(
        val path: String,
        val page: Int,
        val onLoaded: (List<Element>?, String?, () -> Unit) -> Unit,
        val isCurrent: () -> Boolean,
        val preview: Boolean,
    )

    internal val mainHandler = Handler(Looper.getMainLooper())
    internal val renderExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread({ PluginIdentity.claim(); runnable.run() }, "DocuCraft-vector-render").apply { isDaemon = true }
    }
    internal val compressExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread({ PluginIdentity.claim(); runnable.run() }, "DocuCraft-png-encode").apply { isDaemon = true }
    }
    private val elementJobs = PendingWorkQueue<ElementJob>()
    private val elementLock = Any()
    private var elementJobActive = false
    @Volatile private var pluginAppCache: Any? = null
    @Volatile internal var closed = false
        private set

    fun showConfirmDialog(
        message: String,
        cancelLabel: String,
        confirmLabel: String,
        callback: (Boolean) -> Unit,
    ) {
        invokePromise(
            "NativeUIUtils",
            "showRattaDialog",
            listOf(message, cancelLabel, confirmLabel, false),
        ) { value, _ -> callback(value == true) }
    }

    fun showOpenResultDialog(
        resultType: String,
        confirmLabel: String? = null,
        callback: (Boolean?, String?) -> Unit,
    ) {
        invokePromise(
            "NativeUIUtils",
            "showRattaDialog",
            listOf(
                Strings.t("convert_success"),
                Strings.t("return_panel"),
                confirmLabel ?: Strings.t("open_result_type", resultType),
                true,
            ),
        ) { value, error -> callback(value as? Boolean, error) }
    }

    fun openInFileManager(path: String, callback: (Boolean, String?) -> Unit) {
        invokePromise("RTNFileUtils", "openFilePath", listOf(path)) { value, error ->
            if (error != null) AppLog.w(TAG, "openFilePath($path): $error")
            callback(error == null && value != false, error)
        }
    }

    fun showPluginView(onResult: (Boolean) -> Unit) {
        postMain {
            if (closed) { onResult(false); return@postMain }
            try {
                val module = nativeModule("NativePluginManager")
                    ?: throw IllegalStateException("NativePluginManager module is empty")
                val noArgs = module.javaClass.methods.firstOrNull {
                    it.name == "showPluginView" && it.parameterCount == 0
                }
                if (noArgs != null) {
                    noArgs.invoke(module)
                    onResult(true)
                } else {
                    invokePromise("NativePluginManager", "showPluginView", emptyList()) { value, error ->
                        if (error != null) AppLog.w(TAG, "showPluginView: $error")
                        onResult(error == null && value != false)
                    }
                }
            } catch (error: Throwable) {
                AppLog.w(TAG, "showPluginView: ${messageOf(error)}", unwrap(error))
                onResult(false)
            }
        }
    }

    fun openFile(
        path: String,
        page: Int = -1,
        onSubmitted: () -> Unit,
        callback: (Boolean, String?) -> Unit,
    ) {
        if (!File(path).isFile) {
            callback(false, Strings.t("result_file_empty"))
            return
        }
        callHost(
            "openFile",
            listOf(path, page.coerceAtLeast(-1)),
            retryForeground = false,
            onInvoked = onSubmitted,
        ) { value, error -> callback(value == true, error) }
    }

    fun jumpToPage(
        page0: Int,
        onSubmitted: () -> Unit,
        callback: (Boolean, String?) -> Unit,
    ) {
        callHost(
            "jumpToPage",
            listOf(page0.coerceAtLeast(0)),
            retryForeground = false,
            onInvoked = onSubmitted,
        ) { value, error -> callback(error == null && value != false, error) }
    }

    fun showErrorTip(message: String) {
        runNative {
            try {
                val module = nativeModule("NativeUIUtils")
                    ?: throw IllegalStateException("NativeUIUtils module is empty")
                val method = module.javaClass.methods.firstOrNull {
                    it.name == "showErrorTipDialog" && it.parameterCount == 1
                } ?: throw NoSuchMethodException("showErrorTipDialog")
                method.invoke(module, message)
            } catch (error: Throwable) {
                AppLog.e(TAG, "showErrorTip", unwrap(error))
            }
        }
    }

    fun closePluginView(onResult: (Boolean) -> Unit = {}) {
        val completed = AtomicBoolean(false)
        fun finish(success: Boolean) {
            if (completed.compareAndSet(false, true)) postMain { onResult(success) }
        }
        postMain {
            if (closed) {
                finish(false)
                return@postMain
            }
            try {
                val module = nativeModule("NativePluginManager")
                    ?: throw IllegalStateException("NativePluginManager module is empty")
                val methods = module.javaClass.methods.filter { it.name == "closePluginView" }
                val noArgs = methods.firstOrNull { it.parameterCount == 0 }
                if (noArgs != null) {
                    noArgs.invoke(module)
                    finish(true)
                } else {
                    val withPromise = methods.firstOrNull {
                        it.parameterCount == 1 && Promise::class.java.isAssignableFrom(it.parameterTypes[0])
                    } ?: throw NoSuchMethodException("NativePluginManager.closePluginView")
                    withPromise.invoke(module, PromiseImpl(
                        Callback { values -> finish(values.firstOrNull() != false) },
                        Callback { values ->
                            AppLog.w(TAG, "closePluginView rejected: ${values.joinToString()}")
                            finish(false)
                        },
                    ))
                }
            } catch (error: Throwable) {
                AppLog.w(TAG, "closePluginView: ${messageOf(error)}", unwrap(error))
                finish(false)
            }
        }
    }

    fun shutdown() {
        closed = true
        synchronized(elementLock) { elementJobs.clear() }
        renderExecutor.shutdown()
        compressExecutor.shutdown()
    }

    internal fun enqueueElements(
        path: String,
        page: Int,
        highPriority: Boolean,
        isCurrent: () -> Boolean = { true },
        preview: Boolean = false,
        onLoaded: (List<Element>?, String?, () -> Unit) -> Unit,
    ) {
        synchronized(elementLock) {
            if (closed) return
            val job = ElementJob(path, page, onLoaded, isCurrent, preview)
            elementJobs.add(job, highPriority, isCurrent)
            if (elementJobActive) return
            elementJobActive = true
        }
        pumpElementQueue()
    }

    private fun pumpElementQueue() {
        val job = synchronized(elementLock) {
            val next = elementJobs.poll()
            if (next == null) elementJobActive = false
            next
        } ?: return
        callHost(
            "getElements", listOf(job.page, job.path), isCurrent = job.isCurrent,
            retryForeground = !job.preview,
            cacheRetries = if (job.preview) PREVIEW_CACHE_RETRIES else TRAIL_CACHE_RETRY_COUNT,
        ) { result, error ->
            @Suppress("UNCHECKED_CAST")
            val elements = result as? List<Element>
            val finished = AtomicBoolean(false)
            val release = {
                if (finished.compareAndSet(false, true)) {
                    releaseElements(elements.orEmpty()) {
                        postMain { pumpElementQueue() }
                    }
                }
                Unit
            }
            try {
                if (closed || !job.isCurrent()) release() else job.onLoaded(elements, error, release)
            } catch (errorValue: Throwable) {
                AppLog.e(TAG, "element consumer", errorValue)
                release()
            }
        }
    }

    private fun releaseElements(elements: List<Element>, onReleased: () -> Unit) {
        if (elements.isEmpty()) {
            onReleased()
            return
        }
        try {
            reactContext.runOnNativeModulesQueueThread {
                try {
                    val pluginApp = pluginAppCache ?: getPluginApp()
                    ElementCacheRelease.release(pluginApp, elements)
                    AppLog.i(TAG, "[HC-CACHE] released count=${elements.size}")
                } catch (error: Throwable) {
                    AppLog.w(TAG, "[HC-CACHE] release failed count=${elements.size}: ${messageOf(error)}")
                } finally {
                    onReleased()
                }
            }
        } catch (error: Throwable) {
            AppLog.w(TAG, "[HC-CACHE] release queue: ${messageOf(error)}")
            runCatching { ElementCacheRelease.release(getPluginApp(), elements) }
                .onFailure { AppLog.w(TAG, "last release failed", it) }
            onReleased()
        }
    }

    internal fun callHost(
        methodName: String,
        args: List<Any?>,
        retryForeground: Boolean = true,
        attempt: Int = 0,
        onInvoked: (() -> Unit)? = null,
        isCurrent: () -> Boolean = { true },
        cacheAttempt: Int = 0,
        cacheRetries: Int = TRAIL_CACHE_RETRY_COUNT,
        elementFileRetried: Boolean = false,
        callback: (Any?, String?) -> Unit,
    ) {
        if (closed) return
        val elements = methodName == "getElements"
        fun retry(next: Int, cache: Int, delay: Long, fileRetried: Boolean = elementFileRetried) {
            mainHandler.postDelayed({
                callHost(methodName, args, retryForeground, next, onInvoked, isCurrent, cache, cacheRetries, fileRetried, callback)
            }, delay)
        }
        fun fail(message: String) {
            if (retryForeground && isForegroundDenied(message) && attempt + 1 < FOREGROUND_RETRY_COUNT) {
                retry(attempt + 1, cacheAttempt, FOREGROUND_RETRY_MS)
            } else {
                postMain { callback(null, message) }
            }
        }
        runNative {
            if (!isCurrent()) {
                postMain { callback(null, null) }
                return@runNative
            }
            val settled = AtomicBoolean(false)
            val timeout = if (elements) Runnable {
                if (settled.compareAndSet(false, true) && !closed) {
                    callback(null, Strings.t("elements_timeout"))
                }
            } else null
            try {
                val pluginApp = getPluginApp()
                if (elements && pluginApp.javaClass.methods.firstOrNull {
                        it.name == "checkTrailCache" && it.parameterCount == 0
                    }?.invoke(pluginApp) == false) {
                    if (cacheAttempt < cacheRetries) {
                        retry(attempt, cacheAttempt + 1, TRAIL_CACHE_RETRY_MS)
                    } else postMain { callback(null, Strings.t("elements_releasing")) }
                    return@runNative
                }
                val hostClass = Class.forName(HOST_API_CLASS, true, pluginApp.javaClass.classLoader)
                val host = hostClass.getMethod("getInstance").invoke(null)
                    ?: throw IllegalStateException("HostCommonAPI instance is empty")
                val callbackClass = Class.forName(HOST_CALLBACK_CLASS, true, hostClass.classLoader)
                val hostMethod = hostClass.methods.firstOrNull { method ->
                    method.name == methodName &&
                        method.parameterCount == args.size + 2 &&
                        compatible(method.parameterTypes.first(), pluginApp) &&
                        args.indices.all { index ->
                            compatible(method.parameterTypes[index + 1], args[index])
                        } &&
                        method.parameterTypes.last().isAssignableFrom(callbackClass)
                } ?: throw NoSuchMethodException("HostCommonAPI.$methodName/${args.size}")

                val invocationComplete = AtomicBoolean(false)
                val immediateSuccess = AtomicReference<Boolean?>(null)
                val proxy = Proxy.newProxyInstance(
                    callbackClass.classLoader,
                    arrayOf(callbackClass),
                ) { proxyValue, method, values ->
                    when (method.name) {
                        "onResponse" -> {
                            if (settled.compareAndSet(false, true)) {
                                timeout?.let(mainHandler::removeCallbacks)
                                try {
                                    val response = values?.firstOrNull()?.let(::HostResponse)
                                    if (!invocationComplete.get()) immediateSuccess.set(response?.isSuccess == true)
                                    if (response?.isSuccess != true) {
                                        fail(response?.message ?: Strings.t("host_callback_empty"))
                                    } else {
                                        val result = if (elements) ElementFileResponse.read(pluginApp, response.result)
                                            else response.result
                                        postMain { callback(result, null) }
                                    }
                                } catch (error: Throwable) {
                                    immediateSuccess.set(false)
                                    if (elements && error is MissingElementData && !elementFileRetried) {
                                        AppLog.w(TAG, "getElements page=${args.first()} returned null, requesting a fresh file")
                                        retry(attempt, cacheAttempt, TRAIL_CACHE_RETRY_MS, fileRetried = true)
                                    } else {
                                        if (elements) AppLog.w(TAG, "getElements page=${args.first()} decode failed", error)
                                        fail(messageOf(error))
                                    }
                                }
                            }
                            null
                        }
                        "toString" -> "HardcopyHostCallback($methodName)"
                        "hashCode" -> System.identityHashCode(proxyValue)
                        "equals" -> proxyValue === values?.firstOrNull()
                        else -> null
                    }
                }
                if (timeout != null) {
                    mainHandler.postDelayed(timeout, if (retryForeground) ELEMENT_TIMEOUT_MS else PREVIEW_ELEMENT_TIMEOUT_MS)
                }
                hostMethod.invoke(host, *(listOf(pluginApp) + args + proxy).toTypedArray())
                invocationComplete.set(true)
                if (onInvoked != null && immediateSuccess.get() != false) postMain(onInvoked)
            } catch (error: Throwable) {
                timeout?.let(mainHandler::removeCallbacks)
                if (settled.compareAndSet(false, true)) fail(messageOf(error))
            }
        }
    }

    internal fun invokePromise(
        moduleName: String,
        methodName: String,
        args: List<Any?>,
        callback: (Any?, String?) -> Unit,
    ) {
        if (closed) return
        runNative {
            try {
                val module = nativeModule(moduleName)
                    ?: throw IllegalStateException("$moduleName module is empty")
                val method = module.javaClass.methods.firstOrNull { candidate ->
                    candidate.name == methodName &&
                        candidate.parameterCount == args.size + 1 &&
                        Promise::class.java.isAssignableFrom(candidate.parameterTypes.last()) &&
                        args.indices.all { index ->
                            compatible(candidate.parameterTypes[index], args[index])
                        }
                } ?: throw NoSuchMethodException("$moduleName.$methodName/${args.size}")
                val promise = PromiseImpl(
                    Callback { values -> postMain { callback(values.firstOrNull(), null) } },
                    Callback { values ->
                        postMain { callback(null, values.joinToString().ifEmpty { "$methodName rejected" }) }
                    },
                )
                method.invoke(module, *(args + promise).toTypedArray())
            } catch (error: Throwable) {
                postMain { callback(null, messageOf(error)) }
            }
        }
    }

    private fun getPluginApp(): Any {
        pluginAppCache?.let { return it }
        val nativeApi = nativeModule("NativePluginAPI")
            ?: throw IllegalStateException("NativePluginAPI module is empty")
        var owner: Class<*>? = nativeApi.javaClass
        while (owner != null) {
            val field = owner.declaredFields.firstOrNull { it.name == "mPluginApp" }
            if (field != null) {
                field.isAccessible = true
                val pluginApp = field.get(nativeApi)
                    ?: throw IllegalStateException("PluginAppAPI instance is empty")
                pluginAppCache = pluginApp
                return pluginApp
            }
            owner = owner.superclass
        }
        throw NoSuchFieldException("NativePluginAPI.mPluginApp")
    }

    private fun nativeModule(name: String): Any? =
        reactContext.catalystInstance.getNativeModule(name)

    private fun runNative(block: () -> Unit) {
        reactContext.runOnNativeModulesQueueThread {
            if (!closed) block()
        }
    }

    internal fun postMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private fun compatible(type: Class<*>, value: Any?): Boolean {
        if (value == null) return !type.isPrimitive
        val boxed = when (type) {
            java.lang.Integer.TYPE -> Integer::class.java
            java.lang.Double.TYPE -> java.lang.Double::class.java
            java.lang.Float.TYPE -> java.lang.Float::class.java
            java.lang.Long.TYPE -> java.lang.Long::class.java
            java.lang.Boolean.TYPE -> java.lang.Boolean::class.java
            java.lang.Short.TYPE -> java.lang.Short::class.java
            java.lang.Byte.TYPE -> java.lang.Byte::class.java
            java.lang.Character.TYPE -> java.lang.Character::class.java
            else -> type
        }
        return boxed.isInstance(value)
    }

    private fun isForegroundDenied(message: String?): Boolean =
        message?.contains("not allowed to use this API", ignoreCase = true) == true

    private fun unwrap(error: Throwable): Throwable =
        if (error is InvocationTargetException && error.targetException != null) {
            error.targetException
        } else {
            error
        }

    internal fun messageOf(error: Throwable): String {
        val actual = unwrap(error)
        return actual.message ?: actual.javaClass.simpleName
    }

    internal fun isNotePath(path: String): Boolean =
        path.endsWith(".note", ignoreCase = true) || path.endsWith(".mark", ignoreCase = true)
}

package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import com.example.reminders.ReminderNotificationHelper
import com.example.reminders.ReminderScheduler
import org.json.JSONObject
import java.nio.charset.StandardCharsets

class MainActivity : ComponentActivity() {
    companion object {
        const val ASSET_URL = "file:///android_asset/index.html"
        private const val TAG = "TuitionRoutine"
    }

    internal var webView: WebView? = null
        private set

    private var isDarkTheme by mutableStateOf(false)
    private var lastBackPressedMs = 0L

    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingSaveContent: String? = null
    private var pendingSaveFileName: String = "tuition-routine-backup.json"

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val callback = pendingFileCallback
        pendingFileCallback = null
        if (callback != null) {
            callback.onReceiveValue(if (uri != null) arrayOf(uri) else null)
        }
    }

    private val createJsonDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> handleCreateDocumentResult(uri) }

    private val createIcsDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/calendar")
    ) { uri -> handleCreateDocumentResult(uri) }

    private fun handleCreateDocumentResult(uri: Uri?) {
        val content = pendingSaveContent
        val fileName = pendingSaveFileName
        pendingSaveContent = null
        if (uri != null && content != null) {
            val saved = runCatching {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(content.toByteArray(StandardCharsets.UTF_8))
                }
                true
            }.getOrElse { false }
            val msg = if (saved) "Saved $fileName." else "Could not save file."
            val quoted = JSONObject.quote(msg)
            webView?.evaluateJavascript("window.__onFileSaved && window.__onFileSaved($quoted)", null)
        }
    }

    private val requestNotificationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        getSharedPreferences("tuition_routine_perms", MODE_PRIVATE)
            .edit()
            .putBoolean("asked_notifications", true)
            .apply()
        webView?.evaluateJavascript("window.__onPermissionResult && window.__onPermissionResult()", null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ReminderNotificationHelper.ensureChannel(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val view = webView
                if (view == null) {
                    handleExitBack()
                    return
                }
                view.evaluateJavascript(
                    "(function(){return !!(window.__handleBack&&window.__handleBack());})()"
                ) { result ->
                    if (result != "true") {
                        handleExitBack()
                    }
                }
            }
        })

        setContent {
            val bgColor = if (isDarkTheme) Color(0xFF0B1020) else Color(0xFFF3F5FB)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(bgColor)
                    .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime))
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context -> createConfiguredWebView(context) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        webView?.onResume()
        webView?.evaluateJavascript("window.__syncFromNative && window.__syncFromNative()", null)
        ReminderScheduler.rescheduleAll(this)
    }

    override fun onPause() {
        webView?.onPause()
        super.onPause()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        webView?.evaluateJavascript("window.__onSystemThemeChanged && window.__onSystemThemeChanged()", null)
    }

    override fun onDestroy() {
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
        pendingSaveContent = null
        webView?.let { wv ->
            wv.stopLoading()
            wv.removeJavascriptInterface("AndroidBridge")
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.destroy()
        }
        webView = null
        super.onDestroy()
    }

    private fun handleExitBack() {
        val now = System.currentTimeMillis()
        if (now - lastBackPressedMs < 2000L) {
            finish()
        } else {
            lastBackPressedMs = now
            Toast.makeText(this, "Press back again to exit", Toast.LENGTH_SHORT).show()
        }
    }

    private fun applySystemBarTheme(dark: Boolean) {
        isDarkTheme = dark
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !dark
        controller.isAppearanceLightNavigationBars = !dark
        webView?.setBackgroundColor(
            if (dark) AndroidColor.parseColor("#0B1020") else AndroidColor.parseColor("#F3F5FB")
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createConfiguredWebView(context: android.content.Context): WebView {
        val wv = WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(AndroidColor.parseColor("#F3F5FB"))
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = WebView.OVER_SCROLL_NEVER

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                mediaPlaybackRequiresUserGesture = false
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                cacheMode = WebSettings.LOAD_DEFAULT
            }

            addJavascriptInterface(
                WebAppBridge(
                    activity = this@MainActivity,
                    onThemeChange = { dark -> applySystemBarTheme(dark) },
                    onSaveFileRequested = { fileName, mimeType, content ->
                        pendingSaveFileName = fileName
                        pendingSaveContent = content
                        if (mimeType.contains("calendar", ignoreCase = true) || fileName.endsWith(".ics", ignoreCase = true)) {
                            createIcsDocumentLauncher.launch(fileName)
                        } else {
                            createJsonDocumentLauncher.launch(fileName)
                        }
                    },
                    onRequestNotificationPerm = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            requestNotificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                ),
                "AndroidBridge"
            )

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    return handleUriNavigation(uri)
                }

                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    val uri = url?.let { Uri.parse(it) } ?: return false
                    return handleUriNavigation(uri)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    view?.evaluateJavascript("window.__syncFromNative && window.__syncFromNative()", null)
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    pendingFileCallback?.onReceiveValue(null)
                    pendingFileCallback = filePathCallback
                    return try {
                        openDocumentLauncher.launch(arrayOf("application/json", "*/*"))
                        true
                    } catch (e: Exception) {
                        Log.e(TAG, "Unable to open document chooser", e)
                        pendingFileCallback = null
                        false
                    }
                }

                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                    if (consoleMessage != null && consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                        Log.e(TAG, "JS error (${consoleMessage.lineNumber()}): ${consoleMessage.message()}")
                    }
                    return super.onConsoleMessage(consoleMessage)
                }
            }

            loadUrl(ASSET_URL)
        }
        webView = wv
        return wv
    }

    private fun handleUriNavigation(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme == "file" && uri.path?.startsWith("/android_asset/") == true) {
            return false
        }
        val intent = when (scheme) {
            "tel" -> Intent(Intent.ACTION_DIAL, uri)
            "http", "https", "mailto", "geo" -> Intent(Intent.ACTION_VIEW, uri)
            else -> return true
        }
        runCatching { startActivity(intent) }
            .onFailure { Log.w(TAG, "No activity to handle $uri", it) }
        return true
    }
}

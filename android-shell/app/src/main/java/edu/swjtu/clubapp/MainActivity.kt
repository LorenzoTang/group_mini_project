package edu.swjtu.clubapp

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/**
 * 一个最小的 WebView 套壳：
 * 打开电脑上跑的 Ktor 页面，站内链接留在 App 里，站外链接丢给浏览器。
 */
class MainActivity : Activity() {

    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private lateinit var prefs: SharedPreferences

    private var serverUrl: String = ""
    private var errorShown = false
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingReport: ReportDownload? = null

    private data class ReportDownload(val url: Uri, val cookies: String?, val userAgent: String?)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_main)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            val content = findViewById<View>(R.id.web_content)
            val statusBarBackground = findViewById<View>(R.id.status_bar_background)
            content.setOnApplyWindowInsetsListener { view, insets ->
                val safeArea = insets.getInsets(
                    WindowInsets.Type.systemBars() or
                        WindowInsets.Type.displayCutout() or
                        WindowInsets.Type.ime()
                )
                view.setPadding(safeArea.left, safeArea.top, safeArea.right, safeArea.bottom)
                statusBarBackground.layoutParams = statusBarBackground.layoutParams.apply {
                    height = safeArea.top
                }
                WindowInsets.CONSUMED
            }
            content.requestApplyInsets()
        }

        prefs = getSharedPreferences("settings", MODE_PRIVATE)
        web = findViewById(R.id.web)
        progress = findViewById(R.id.progress)

        web.settings.apply {
            javaScriptEnabled = true          // 页面没有 JS 也能用，但 Ktor 模板里的交互需要它
            domStorageEnabled = true          // 允许 localStorage（勾选状态要用）
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportZoom(false)             // 关掉双指缩放，更像原生 App
            builtInZoomControls = false
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = true
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = false
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }
        // 打开 chrome://inspect 可以远程调试 App 里的页面，发布前记得关掉
        WebView.setWebContentsDebuggingEnabled(true)

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            @Suppress("DEPRECATION")
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                if (fileChooserCallback != null) {
                    filePathCallback.onReceiveValue(null)
                    return true
                }
                fileChooserCallback = filePathCallback
                try {
                    startActivityForResult(fileChooserParams.createIntent(), CHOOSE_IMAGE)
                } catch (_: ActivityNotFoundException) {
                    fileChooserCallback = null
                    filePathCallback.onReceiveValue(null)
                    Toast.makeText(this@MainActivity, "找不到可用的图片选择器", Toast.LENGTH_SHORT).show()
                }
                return true
            }
        }

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                openExternallyIfNeeded(request.url)

            override fun onPageFinished(view: WebView, url: String?) {
                errorShown = false
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && !errorShown) {
                    errorShown = true
                    showOfflineDialog()
                }
            }
        }

        web.setDownloadListener { url, userAgent, disposition, mimeType, _ ->
            if (mimeType?.substringBefore(';')?.trim()?.equals("text/csv", ignoreCase = true) == true) {
                chooseReportDestination(url, userAgent, disposition)
            }
        }

        val saved = prefs.getString(KEY_URL, null)
        if (saved.isNullOrBlank()) {
            askServerUrl("第一次使用，先填电脑上的服务地址")
        } else {
            open(saved)
        }
    }

    @Deprecated("向 WebView 返回系统图片选择器的结果")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SAVE_REPORT) {
            val report = pendingReport
            pendingReport = null
            val destination = data?.data
            if (resultCode == RESULT_OK && report != null && destination?.scheme == "content") {
                saveReport(report, destination)
            }
            return
        }
        if (requestCode != CHOOSE_IMAGE) return
        val callback = fileChooserCallback
        fileChooserCallback = null
        val uri = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            ?.singleOrNull()
            ?.takeIf { it.scheme == "content" }
        callback?.onReceiveValue(uri?.let { arrayOf(it) })
    }

    @Suppress("DEPRECATION")
    private fun chooseReportDestination(url: String, userAgent: String?, disposition: String?) {
        val target = Uri.parse(url)
        val server = Uri.parse(serverUrl)
        if (pendingReport != null || target.scheme !in listOf("http", "https") ||
            target.scheme != server.scheme || !target.host.equals(server.host, ignoreCase = true) ||
            effectivePort(target) != effectivePort(server)
        ) return

        val filename = URLUtil.guessFileName(url, disposition, "text/csv")
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/csv")
            .putExtra(Intent.EXTRA_TITLE, filename)
        pendingReport = ReportDownload(target, CookieManager.getInstance().getCookie(url), userAgent)
        try {
            startActivityForResult(intent, SAVE_REPORT)
        } catch (_: ActivityNotFoundException) {
            pendingReport = null
            Toast.makeText(this, "找不到可用的文件保存界面", Toast.LENGTH_SHORT).show()
        }
    }

    private fun effectivePort(uri: Uri): Int =
        if (uri.port != -1) uri.port else if (uri.scheme == "https") 443 else 80

    private fun saveReport(report: ReportDownload, destination: Uri) {
        Thread {
            val message = try {
                val connection = URI(report.url.toString()).toURL().openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 30_000
                    connection.instanceFollowRedirects = false
                    report.cookies?.let { connection.setRequestProperty("Cookie", it) }
                    report.userAgent?.let { connection.setRequestProperty("User-Agent", it) }
                    if (connection.responseCode != HttpURLConnection.HTTP_OK ||
                        connection.contentType?.substringBefore(';')?.trim()?.equals("text/csv", ignoreCase = true) != true
                    ) throw IOException("CSV download was rejected")
                    connection.inputStream.use { input ->
                        val output = contentResolver.openOutputStream(destination, "wt") ?: throw IOException("Cannot open report file")
                        output.use { input.copyTo(it) }
                    }
                } finally {
                    connection.disconnect()
                }
                "CSV 已保存"
            } catch (_: Exception) {
                "保存失败，请确认登录状态和网络后重试"
            }
            runOnUiThread {
                if (!isDestroyed) Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private fun open(url: String) {
        serverUrl = url.trim().trimEnd('/')
        web.loadUrl(serverUrl)
    }

    /** 站内链接留在 WebView；站外链接（比如 mailto、别的网站）交给系统处理。 */
    private fun openExternallyIfNeeded(uri: Uri): Boolean {
        if (uri.scheme != "http" && uri.scheme != "https") {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            return true
        }
        val serverHost = runCatching { Uri.parse(serverUrl).host }.getOrNull()
        if (uri.host == serverHost) return false

        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            .onFailure { Toast.makeText(this, "没有能打开这个链接的应用", Toast.LENGTH_SHORT).show() }
        return true
    }

    private fun askServerUrl(message: String) {
        val input = EditText(this).apply {
            hint = DEFAULT_URL
            setText(prefs.getString(KEY_URL, DEFAULT_URL))
            setSingleLine(true)
        }
        val box = FrameLayout(this).apply {
            val pad = dp(20)
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }

        AlertDialog.Builder(this)
            .setTitle("连接服务器")
            .setMessage("$message\n\n手机和电脑要连同一个 Wi-Fi；IP 用电脑的局域网地址（cmd 里输入 ipconfig 看 IPv4）。")
            .setView(box)
            .setCancelable(false)
            .setPositiveButton("连接") { _, _ -> submitUrl(input.text.toString()) }
            .setNegativeButton("退出") { _, _ -> finish() }
            .show()
    }

    private fun submitUrl(raw: String) {
        val text = raw.trim()
        if (!text.startsWith("http://") && !text.startsWith("https://")) {
            Toast.makeText(this, "地址要以 http:// 开头", Toast.LENGTH_LONG).show()
            askServerUrl("地址格式不对")
            return
        }
        prefs.edit().putString(KEY_URL, text).apply()
        open(text)
    }

    private fun showOfflineDialog() {
        AlertDialog.Builder(this)
            .setTitle("连不上服务器")
            .setMessage(
                "检查三件事：\n" +
                    "1. 电脑上的 Ktor 服务还在运行\n" +
                    "2. 手机和电脑连的是同一个 Wi-Fi\n" +
                    "3. 地址里的 IP 是电脑的局域网 IPv4\n\n" +
                    "当前地址：$serverUrl"
            )
            .setPositiveButton("重试") { _, _ -> web.reload() }
            .setNeutralButton("改地址") { _, _ -> askServerUrl("换一个服务器地址") }
            .setNegativeButton("关闭", null)
            .show()
    }

    @Deprecated("Activity 的旧 API，够用")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onPause() {
        web.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
    }

    override fun onDestroy() {
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        web.destroy()
        super.onDestroy()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    companion object {
        private const val CHOOSE_IMAGE = 100
        private const val SAVE_REPORT = 101
        private const val KEY_URL = "server_url"
        private const val DEFAULT_URL = "http://192.168.1.100:8080"
    }
}

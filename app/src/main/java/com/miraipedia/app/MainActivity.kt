package com.miraipedia.app

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.URLUtil
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsControllerCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.fendi.app.R
import com.fendi.app.BuildConfig

/**
 * Template WebView generik — semua pengaturan dibaca dari BuildConfig,
 * yang nilainya berasal dari app-config.properties di root proyek.
 * TIDAK ada link, nama situs, atau package yang di-hardcode di file ini.
 *
 * ATURAN STATUS BAR (wajib, permintaan pemilik):
 * - JANGAN fullscreen / immersive. Status bar Android WAJIB tetap
 *   kelihatan (jam, baterai, sinyal, notifikasi).
 * - JANGAN pakai FLAG_FULLSCREEN, SYSTEM_UI_FLAG_FULLSCREEN, atau
 *   WindowInsetsController yang menyembunyikan status bar.
 * - WebView mulai DI BAWAH status bar: root layout memakai
 *   android:fitsSystemWindows="true" (lihat activity_main.xml).
 * - Warna ikon status bar menyesuaikan tema (light/dark) — lihat
 *   setupStatusBar() di bawah dan STATUS_BAR_STYLE di config.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var splashView: View

    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var errorShown = false

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = mutableListOf<Uri>()
        result.data?.let { intent ->
            intent.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
            } ?: intent.data?.let { uris.add(it) }
        }
        fileChooserCallback?.onReceiveValue(uris.toTypedArray())
        fileChooserCallback = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Status bar tetap kelihatan — tidak ada flag fullscreen di sini.
        setupStatusBar()

        webView = findViewById(R.id.webView)
        swipeRefresh = findViewById(R.id.swipeRefresh)
        splashView = findViewById(R.id.splashView)

        setupWebView()
        setupPullToRefresh()
        setupBackButton()

        if (savedInstanceState == null) {
            webView.loadUrl(BuildConfig.WEBVIEW_URL)
        }
        if (BuildConfig.ENABLE_SPLASH) {
            // Sembunyikan splash paling lambat 3 detik, walau halaman lambat.
            Handler(Looper.getMainLooper()).postDelayed(
                { splashView.visibility = View.GONE }, 3000
            )
        } else {
            splashView.visibility = View.GONE
        }
    }

    /**
     * Warna ikon status bar menyesuaikan tema.
     * STATUS_BAR_STYLE dari config: "auto" (disarankan), "light", atau "dark".
     * - light: latar status bar terang -> ikon GELAP (isAppearanceLightStatusBars = true)
     * - dark:  latar status bar gelap  -> ikon TERANG (false)
     * - auto:  ikut mode malam HP (siang = ikon gelap, malam = ikon terang)
     * Status bar TIDAK pernah disembunyikan di sini.
     */
    private fun setupStatusBar() {
        val isNight = (resources.configuration.uiMode
            and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val lightIcons = when (BuildConfig.STATUS_BAR_STYLE.lowercase()) {
            "light" -> true
            "dark" -> false
            else -> !isNight // auto
        }
        WindowInsetsControllerCompat(window, window.decorView)
            .isAppearanceLightStatusBars = lightIcons
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val settings: WebSettings = webView.settings
        settings.javaScriptEnabled = BuildConfig.ENABLE_JAVASCRIPT
        settings.domStorageEnabled = BuildConfig.ENABLE_DOM_STORAGE
        settings.databaseEnabled = BuildConfig.ENABLE_DOM_STORAGE
        settings.setSupportZoom(BuildConfig.ENABLE_ZOOM)
        settings.builtInZoomControls = BuildConfig.ENABLE_ZOOM
        settings.displayZoomControls = false
        settings.allowFileAccess = BuildConfig.ENABLE_FILE_UPLOAD
        settings.allowContentAccess = true
        settings.cacheMode = if (BuildConfig.ENABLE_CACHE) {
            WebSettings.LOAD_DEFAULT
        } else {
            WebSettings.LOAD_NO_CACHE
        }
        settings.mixedContentMode = if (BuildConfig.ALLOW_MIXED_CONTENT) {
            WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        } else {
            WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        if (BuildConfig.USER_AGENT.isNotBlank()) {
            settings.userAgentString = BuildConfig.USER_AGENT
        } else {
            settings.userAgentString = settings.userAgentString.replace("; wv", "")
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        // Bridge untuk tombol "Coba lagi" di halaman offline:
        // memuat ulang website asli, bukan halaman offline itu sendiri.
        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun retry() {
                runOnUiThread {
                    errorShown = false
                    webView.loadUrl(BuildConfig.WEBVIEW_URL)
                }
            }
        }, "AndroidRetry")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                return handleExternalUrl(url)
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return url?.let { handleExternalUrl(it) } ?: false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                swipeRefresh.isRefreshing = false
                if (BuildConfig.ENABLE_SPLASH) splashView.visibility = View.GONE
                errorShown = false
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true && !errorShown) {
                    errorShown = true
                    swipeRefresh.isRefreshing = false
                    splashView.visibility = View.GONE
                    // Halaman offline generik (tanpa nama situs tertentu).
                    view?.loadUrl("file:///android_asset/offline.html")
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            // Upload file (input type=file di website).
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                if (!BuildConfig.ENABLE_FILE_UPLOAD) return false
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                return try {
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }
                    filePickerLauncher.launch(
                        Intent.createChooser(intent, getString(R.string.choose_file))
                    )
                    true
                } catch (e: ActivityNotFoundException) {
                    fileChooserCallback = null
                    false
                }
            }
        }

        if (BuildConfig.ENABLE_DOWNLOAD) {
            webView.setDownloadListener(DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                try {
                    val request = DownloadManager.Request(Uri.parse(url)).apply {
                        setMimeType(mimeType)
                        addRequestHeader("User-Agent", userAgent)
                        setTitle(URLUtil.guessFileName(url, contentDisposition, mimeType))
                        setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                        )
                        setDestinationInExternalPublicDir(
                            Environment.DIRECTORY_DOWNLOADS,
                            URLUtil.guessFileName(url, contentDisposition, mimeType)
                        )
                    }
                    val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    dm.enqueue(request)
                    Toast.makeText(
                        this, getString(R.string.download_started), Toast.LENGTH_SHORT
                    ).show()
                } catch (e: Exception) {
                    Toast.makeText(
                        this, getString(R.string.download_failed), Toast.LENGTH_SHORT
                    ).show()
                }
            })
        }
    }

    /**
     * Link yang dibuka DI LUAR WebView: telpon, email, WhatsApp, Telegram,
     * Play Store, dan semua link ke domain lain (bukan host di WEBVIEW_URL).
     * Link ke host yang sama dan login Google tetap dibuka di dalam WebView.
     */
    private fun handleExternalUrl(url: String): Boolean {
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase() ?: return false
        val configHost = Uri.parse(BuildConfig.WEBVIEW_URL).host?.lowercase()

        val externalSchemes = setOf("tel", "mailto", "sms", "whatsapp", "tg", "market", "intent")
        val externalHosts = setOf("wa.me", "api.whatsapp.com", "t.me", "telegram.me")
        val isExternalHost = uri.host?.lowercase() in externalHosts ||
            uri.host?.lowercase() == "play.google.com" &&
            uri.path?.startsWith("/store") == true

        val host = uri.host?.lowercase()
        val isGoogleAuth = host == "accounts.google.com" ||
            host == "accounts.youtube.com" ||
            host?.endsWith(".google.com") == true ||
            host?.endsWith(".gstatic.com") == true ||
            host?.endsWith(".googleapis.com") == true ||
            host?.endsWith(".firebaseapp.com") == true

        val isInternal = host == configHost ||
            (configHost != null && host?.endsWith(".$configHost") == true) ||
            isGoogleAuth

        if (scheme in externalSchemes || isExternalHost || (!isInternal && scheme in setOf("http", "https"))) {
            return try {
                val intent = if (scheme == "intent") {
                    Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                } else {
                    Intent(Intent.ACTION_VIEW, uri)
                }
                startActivity(intent)
                true
            } catch (e: Exception) {
                false
            }
        }
        return false // muat di dalam WebView
    }

    private fun setupPullToRefresh() {
        swipeRefresh.isEnabled = BuildConfig.ENABLE_PULL_TO_REFRESH
        // PENTING: refresh hanya boleh jalan kalau WebView sudah mentok di
        // paling atas. Tanpa ini, SwipeRefreshLayout merebut gesture scroll
        // ke atas di tengah halaman, sehingga mau scroll balik ke atas
        // malah jadi refresh terus.
        swipeRefresh.setOnChildScrollUpCallback { _, _ ->
            webView.canScrollVertically(-1)
        }
        swipeRefresh.setOnRefreshListener {
            // Kalau yang tampil halaman offline, reload harus kembali ke
            // website asli, bukan memuat ulang halaman offline itu sendiri.
            if (webView.url?.startsWith("file:///android_asset/offline.html") == true) {
                errorShown = false
                webView.loadUrl(BuildConfig.WEBVIEW_URL)
            } else {
                webView.reload()
            }
        }
    }

    private fun setupBackButton() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        webView.restoreState(savedInstanceState)
    }
}

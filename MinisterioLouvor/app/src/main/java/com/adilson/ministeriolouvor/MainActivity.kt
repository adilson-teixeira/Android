package com.adilson.ministeriolouvor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView

    // Callback do input file do HTML, aguardando o arquivo escolhido
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = fileChooserCallback
            fileChooserCallback = null
            if (callback == null) return@registerForActivityResult
            val uris = if (result.resultCode == Activity.RESULT_OK) {
                WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
            } else {
                null
            }
            callback.onReceiveValue(uris)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        hideSystemBars()

        webView = findViewById(R.id.webView)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = true
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = false
            displayZoomControls = false
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                return if (url.startsWith("file:///android_asset/") || url.startsWith("data:") || url.startsWith("blob:")) {
                    false
                } else {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    true
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                // Cancela uma escolha anterior que tenha ficado pendente
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                return try {
                    val intent = fileChooserParams.createIntent().apply {
                        // Aceita qualquer arquivo para o repertorio.json
                        // nunca aparecer bloqueado no seletor; o HTML valida.
                        type = "*/*"
                        removeExtra(Intent.EXTRA_MIME_TYPES)
                    }
                    fileChooserLauncher.launch(intent)
                    true
                } catch (e: Exception) {
                    fileChooserCallback = null
                    filePathCallback.onReceiveValue(null)
                    false
                }
            }
        }
        setupDownloads()
        webView.loadUrl("file:///android_asset/ministerio-de-louvor.html")
    }

    // Ponte para o botão "Salvar avulso" do HTML: o WebView não baixa
    // arquivo blob sozinho, então o HTML entrega o conteúdo aqui e o
    // app grava o JSON na pasta Downloads do aparelho.
    inner class DownloadBridge {
        @JavascriptInterface
        fun saveBase64(filename: String, mimeType: String, dataUrl: String) {
            runOnUiThread {
                try {
                    val base64 = dataUrl.substringAfter(",", "")
                    if (base64.isEmpty()) throw IllegalStateException("vazio")
                    saveDownload(filename, mimeType, Base64.decode(base64, Base64.DEFAULT))
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity,
                        "Não consegui salvar o arquivo do avulso.",
                        Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun saveDownload(filename: String, mimeType: String, bytes: ByteArray) {
        val safeName = filename.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "avulso.json" }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType.ifBlank { "application/json" })
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("sem uri")
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    ?: throw IllegalStateException("sem stream")
            } else {
                val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
                FileOutputStream(File(dir, safeName)).use { it.write(bytes) }
            }
            Toast.makeText(this, "Salvo em Downloads: $safeName",
                Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Não consegui salvar $safeName.",
                Toast.LENGTH_LONG).show()
        }
    }

    private fun setupDownloads() {
        webView.addJavascriptInterface(DownloadBridge(), "AndroidDownload")
        webView.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            var filename = URLUtil.guessFileName(url, contentDisposition, mimeType)
            if (filename.isNullOrBlank() || !filename.endsWith(".json", true)) {
                filename = "avulso.json"
            }
            val mime = if (mimeType.isNullOrBlank()) "application/json" else mimeType
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                val js = """
                    (function(){fetch('$url')
                    .then(function(r){return r.blob();})
                    .then(function(b){var fr=new FileReader();
                    fr.onload=function(){AndroidDownload.saveBase64('$filename','$mime',fr.result);};
                    fr.readAsDataURL(b);})
                    .catch(function(e){AndroidDownload.saveBase64('$filename','$mime','');});})();
                    """.trimIndent()
                webView.evaluateJavascript(js, null)
            } else {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        }
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}

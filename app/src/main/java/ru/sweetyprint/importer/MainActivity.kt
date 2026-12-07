package ru.sweetyprint.importer

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private val prefsName = "sweetyprint_importer_prefs"

    private data class CategoryOption(val id: Int, val name: String) {
        override fun toString(): String = name
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        progressBar = findViewById(R.id.progressBar)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        }

        webView.addJavascriptInterface(Bridge(), "AndroidBridge")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                return !(url.startsWith("http://") || url.startsWith("https://"))
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                progressBar.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                progressBar.visibility = View.GONE
            }
        }

        findViewById<Button>(R.id.btnBack).setOnClickListener {
            if (webView.canGoBack()) webView.goBack()
        }

        findViewById<Button>(R.id.btnHome).setOnClickListener {
            webView.loadUrl("https://makerworld.com/ru")
        }

        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            showSettingsDialog()
        }

        findViewById<Button>(R.id.btnImport).setOnClickListener {
            val token = getSavedToken()
            if (token.isBlank()) {
                Toast.makeText(this, "Сначала укажи ключ плагина в настройках (⚙)", Toast.LENGTH_LONG).show()
                showSettingsDialog()
            } else {
                extractAndShowDialog()
            }
        }

        val sharedUrl = extractUrlFromIntent(intent)
        if (sharedUrl != null) {
            webView.loadUrl(sharedUrl)
        } else {
            webView.loadUrl("https://makerworld.com/ru")
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val sharedUrl = extractUrlFromIntent(intent)
        if (sharedUrl != null) {
            webView.loadUrl(sharedUrl)
        }
    }

    private fun extractUrlFromIntent(intent: Intent?): String? {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return null
            val match = Regex("https?://[^\\s]+").find(sharedText)
            return match?.value
        }
        return null
    }

    private fun extractAndShowDialog() {
        Toast.makeText(this, "Собираем фото, описание и параметры...", Toast.LENGTH_SHORT).show()
        val js = """
            (async function() {
                try {
                    const ogTitle = document.querySelector('meta[property="og:title"]')?.content || '';
                    const h1 = document.querySelector('h1')?.innerText || '';
                    let title = (h1 || ogTitle || document.title || '').replace(/\s*[-|—]\s*(MakerWorld|Printables|Thingiverse|Cults3D).*$/i, '').trim();

                    const ogDesc = document.querySelector('meta[property="og:description"]')?.content || '';
                    const descEl = document.querySelector('[class*="desc" i], [class*="rich-text" i], [class*="markdown" i], article');
                    let description = (descEl?.innerText || ogDesc || '').trim();
                    if (description.length > 2500) description = description.slice(0, 2500);

                    const bodyText = document.body?.innerText || '';
                    let weight = 0;
                    const wMatch = bodyText.match(/(\d+(?:[.,]\d+)?)\s*(?:g|gr|grams|г|гр)\b/i);
                    if (wMatch) weight = parseFloat(wMatch[1].replace(',', '.')) || 0;

                    let mins = 0;
                    const hmMatch = bodyText.match(/(\d+)\s*(?:h|hr|hrs|ч|час[а-я]*)\s*(\d+)\s*(?:m|min|mins|мин[а-я]*)/i);
                    if (hmMatch) {
                        mins = (parseInt(hmMatch[1], 10) * 60) + parseInt(hmMatch[2], 10);
                    } else {
                        const hOnly = bodyText.match(/(\d+(?:[.,]\d+)?)\s*(?:h|hr|hrs|ч|час[а-я]*)\b/i);
                        if (hOnly) mins = Math.round(parseFloat(hOnly[1].replace(',', '.')) * 60);
                    }

                    let material = 'PLA';
                    const matMatch = bodyText.match(/\b(PLA\+|PLA|PETG|TPU|ABS|ASA)\b/i);
                    if (matMatch) material = matMatch[1].toUpperCase();

                    const candidates = [];
                    const addCandidate = (u) => {
                        if (!u || typeof u !== 'string') return;
                        if (u.startsWith('//')) u = 'https:' + u;
                        if (!/^https?:\/\//i.test(u)) return;
                        if (/(avatar|icon|logo|badge|emoji|sprite|\.svg)/i.test(u)) return;
                        const clean = u.split('?')[0];
                        if (!candidates.some(x => x.split('?')[0] === clean)) candidates.push(u);
                    };

                    const ogImg = document.querySelector('meta[property="og:image"]')?.content;
                    addCandidate(ogImg);

                    document.querySelectorAll('img').forEach(img => {
                        const src = img.currentSrc || img.src || img.getAttribute('data-src') || '';
                        const w = img.naturalWidth || img.width || 0;
                        const h = img.naturalHeight || img.height || 0;
                        if (w >= 180 || h >= 180 || /(makerworld|bblmw|printables|thingiverse|cults3d)/i.test(src)) {
                            addCandidate(src);
                        }
                    });

                    const blobToDataUrl = (blob) => new Promise((resolve) => {
                        const reader = new FileReader();
                        reader.onloadend = () => resolve(typeof reader.result === 'string' ? reader.result : '');
                        reader.onerror = () => resolve('');
                        reader.readAsDataURL(blob);
                    });

                    const fetchedImages = [];
                    for (const imgUrl of candidates.slice(0, 6)) {
                        try {
                            const resp = await fetch(imgUrl, { credentials: 'include' });
                            if (resp.ok) {
                                const blob = await resp.blob();
                                if (blob && blob.size > 1024 && blob.size < 6 * 1024 * 1024) {
                                    const dataUrl = await blobToDataUrl(blob);
                                    if (dataUrl.startsWith('data:image/')) {
                                        fetchedImages.push(dataUrl);
                                        continue;
                                    }
                                }
                            }
                        } catch (e) {}
                        fetchedImages.push(imgUrl);
                    }

                    const payload = JSON.stringify({
                        source_url: location.href,
                        title: title,
                        description: description,
                        weight_grams: weight,
                        print_minutes: mins,
                        material: material,
                        images: fetchedImages.slice(0, 6)
                    });
                    AndroidBridge.onExtracted(payload);
                } catch (e) {
                    AndroidBridge.onError(e.message || 'JS extract error');
                }
            })();
        """.trimIndent()

        webView.evaluateJavascript(js, null)
    }

    inner class Bridge {
        @JavascriptInterface
        fun onExtracted(jsonStr: String) {
            runOnUiThread {
                showConfirmDialog(jsonStr)
            }
        }

        @JavascriptInterface
        fun onError(err: String) {
            runOnUiThread {
                Toast.makeText(this@MainActivity, "Ошибка чтения страницы: $err", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showConfirmDialog(jsonStr: String) {
        val obj = JSONObject(jsonStr)
        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        scroll.addView(layout)

        val lblTitle = TextView(this).apply { text = "Название товара" }
        val inputTitle = EditText(this).apply {
            hint = "Название товара"
            setText(obj.optString("title"))
        }

        val lblCategory = TextView(this).apply {
            text = "Категория WooCommerce"
            setPadding(0, 12, 0, 4)
        }
        val categories = mutableListOf(
            CategoryOption(0, "Автоопределение по тексту"),
            CategoryOption(0, "Вязаный 3D-декор"),
            CategoryOption(0, "Фигурки"),
            CategoryOption(0, "Для дома"),
            CategoryOption(0, "Подарки"),
            CategoryOption(0, "На заказ")
        )
        var selectedCategoryName = ""
        val spinnerCat = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, categories)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    selectedCategoryName = if (position == 0) "" else categories[position].name
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        val lblWeight = TextView(this).apply {
            text = "Вес пластика (г)"
            setPadding(0, 12, 0, 4)
        }
        val inputWeight = EditText(this).apply {
            hint = "Вес пластика (г)"
            val w = obj.optDouble("weight_grams", 0.0)
            if (w > 0) setText(w.toString())
        }

        val lblMins = TextView(this).apply {
            text = "Время печати (мин)"
            setPadding(0, 12, 0, 4)
        }
        val inputMins = EditText(this).apply {
            hint = "Время печати (мин)"
            val m = obj.optInt("print_minutes", 0)
            if (m > 0) setText(m.toString())
        }

        val lblMat = TextView(this).apply {
            text = "Материал"
            setPadding(0, 12, 0, 4)
        }
        val inputMat = EditText(this).apply {
            hint = "Материал (PLA, PETG...)"
            setText(obj.optString("material", "PLA"))
        }

        val lblPrice = TextView(this).apply {
            text = "Цена ₽ (пусто = авторасчёт плагина)"
            setPadding(0, 12, 0, 4)
        }
        val inputPrice = EditText(this).apply {
            hint = "Авторасчёт"
        }

        val lblDesc = TextView(this).apply {
            text = "Описание товара"
            setPadding(0, 12, 0, 4)
        }
        val inputDesc = EditText(this).apply {
            hint = "Описание товара"
            minLines = 3
            maxLines = 6
            setText(obj.optString("description"))
        }

        val btnAiGen = Button(this).apply {
            text = "✨ ИИ: название и описание (2 предложения)"
            setPadding(16, 16, 16, 16)
        }

        layout.addView(lblTitle)
        layout.addView(inputTitle)
        layout.addView(lblCategory)
        layout.addView(spinnerCat)
        layout.addView(lblWeight)
        layout.addView(inputWeight)
        layout.addView(lblMins)
        layout.addView(inputMins)
        layout.addView(lblMat)
        layout.addView(inputMat)
        layout.addView(lblPrice)
        layout.addView(inputPrice)
        layout.addView(lblDesc)
        layout.addView(inputDesc)
        layout.addView(btnAiGen)

        val imgsCount = obj.optJSONArray("images")?.length() ?: 0

        val dialog = AlertDialog.Builder(this)
            .setTitle("Импорт в SweetyPrint (фото: $imgsCount)")
            .setView(scroll)
            .setPositiveButton("Создать товар") { _, _ ->
                obj.put("title", inputTitle.text.toString().trim())
                obj.put("weight_grams", inputWeight.text.toString().toDoubleOrNull() ?: 0.0)
                obj.put("print_minutes", inputMins.text.toString().toIntOrNull() ?: 0)
                obj.put("material", inputMat.text.toString().trim())
                obj.put("regular_price", inputPrice.text.toString().trim())
                obj.put("description", inputDesc.text.toString().trim())
                if (selectedCategoryName.isNotBlank()) {
                    obj.put("category_name", selectedCategoryName)
                }
                sendToWordPress(obj)
            }
            .setNegativeButton("Отмена", null)
            .create()

        btnAiGen.setOnClickListener {
            val aiKey = getSavedAiKey()
            if (aiKey.isBlank()) {
                Toast.makeText(this, "Укажи OpenRouter / AI ключ в настройках (⚙)", Toast.LENGTH_LONG).show()
                showSettingsDialog()
                return@setOnClickListener
            }
            generateTitleAndDescriptionWithAi(
                currentTitle = inputTitle.text.toString().trim(),
                currentDesc = inputDesc.text.toString().trim(),
                material = inputMat.text.toString().trim(),
                weight = inputWeight.text.toString().trim(),
                mins = inputMins.text.toString().trim(),
                onResult = { newTitle, newDesc ->
                    if (newTitle.isNotBlank()) inputTitle.setText(newTitle)
                    if (newDesc.isNotBlank()) inputDesc.setText(newDesc)
                    Toast.makeText(this, "Готово ✓", Toast.LENGTH_SHORT).show()
                }
            )
        }

        dialog.show()
    }

    private fun generateTitleAndDescriptionWithAi(
        currentTitle: String,
        currentDesc: String,
        material: String,
        weight: String,
        mins: String,
        onResult: (String, String) -> Unit
    ) {
        val aiKey = getSavedAiKey()
        val aiBase = getSavedAiBase().trimEnd('/')
        val aiModel = getSavedAiModel()

        Toast.makeText(this, "Генерируем через ИИ...", Toast.LENGTH_SHORT).show()

        Thread {
            try {
                val prompt = """
                    Ты помогаешь заполнить карточку товара для магазина 3D-печати SweetyPrint.
                    Исходное название: $currentTitle
                    Материал: $material, вес: $weight г, время печати: $mins мин.
                    Исходное описание: ${currentDesc.take(800)}

                    Верни строго JSON без markdown-обёрток вида:
                    {"title":"короткое понятное название на русском без лишних тегов","description":"тёплое и живое описание ровно в 2 предложения на русском языке"}
                """.trimIndent()

                val bodyJson = JSONObject().apply {
                    put("model", aiModel)
                    put("messages", JSONArray().apply {
                        put(JSONObject().apply {
                            put("role", "user")
                            put("content", prompt)
                        })
                    })
                }

                val url = URL("$aiBase/chat/completions")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 25000
                    readTimeout = 45000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("Authorization", "Bearer $aiKey")
                    setRequestProperty("HTTP-Referer", "https://sweetyprint.ru")
                    setRequestProperty("X-Title", "SweetyPrint Importer")
                }

                OutputStreamWriter(conn.outputStream, "UTF-8").use { writer ->
                    writer.write(bodyJson.toString())
                }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val raw = stream?.bufferedReader()?.use { it.readText() } ?: ""

                if (code !in 200..299) {
                    runOnUiThread {
                        Toast.makeText(this, "Ошибка ИИ (HTTP $code): ${raw.take(180)}", Toast.LENGTH_LONG).show()
                    }
                    return@Thread
                }

                val respObj = JSONObject(raw)
                val content = respObj.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content", "")
                    ?.trim() ?: ""

                val cleaned = content
                    .removePrefix("```json")
                    .removePrefix("```")
                    .removeSuffix("```")
                    .trim()

                val jsonStart = cleaned.indexOf('{')
                val jsonEnd = cleaned.lastIndexOf('}')
                if (jsonStart >= 0 && jsonEnd > jsonStart) {
                    val parsed = JSONObject(cleaned.substring(jsonStart, jsonEnd + 1))
                    val t = parsed.optString("title", currentTitle)
                    val d = parsed.optString("description", currentDesc)
                    runOnUiThread { onResult(t, d) }
                } else {
                    runOnUiThread { onResult(currentTitle, cleaned.take(400)) }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Ошибка запроса к ИИ: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun sendToWordPress(payload: JSONObject) {
        val siteUrl = getSavedSiteUrl().trimEnd('/')
        val token = getSavedToken()

        Toast.makeText(this, "Отправляем в SweetyPrint...", Toast.LENGTH_SHORT).show()

        Thread {
            try {
                val url = URL("$siteUrl/wp-json/sp-3d-importer/v1/import")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 30000
                    readTimeout = 45000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("X-SP-Importer-Key", token)
                }

                OutputStreamWriter(conn.outputStream, "UTF-8").use { writer ->
                    writer.write(payload.toString())
                }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val responseText = stream?.bufferedReader()?.use { it.readText() } ?: ""

                runOnUiThread {
                    if (code in 200..299) {
                        val resJson = JSONObject(responseText)
                        val pid = resJson.optInt("product_id", 0)
                        val price = resJson.optString("price", "")
                        val pics = resJson.optInt("images_count", 0)
                        AlertDialog.Builder(this)
                            .setTitle("Товар создан!")
                            .setMessage("ID товара: #$pid\nЦена: $price ₽\nЗагружено фото: $pics")
                            .setPositiveButton("Открыть на сайте") { _, _ ->
                                val viewUrl = resJson.optString("view_url")
                                if (viewUrl.isNotBlank()) webView.loadUrl(viewUrl)
                            }
                            .setNegativeButton("Закрыть", null)
                            .show()
                    } else {
                        AlertDialog.Builder(this)
                            .setTitle("Ошибка HTTP $code")
                            .setMessage(responseText.take(600))
                            .setPositiveButton("ОК", null)
                            .show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Ошибка сети: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun showSettingsDialog() {
        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        scroll.addView(layout)

        val inputUrl = EditText(this).apply {
            hint = "Адрес сайта (https://sweetyprint.ru)"
            setText(getSavedSiteUrl())
        }
        val inputKey = EditText(this).apply {
            hint = "Ключ мобильного импортера из плагина"
            setText(getSavedToken())
        }
        val inputAiKey = EditText(this).apply {
            hint = "OpenRouter / AI API Key"
            setText(getSavedAiKey())
        }
        val inputAiBase = EditText(this).apply {
            hint = "AI Base URL (https://openrouter.ai/api/v1)"
            setText(getSavedAiBase())
        }
        val inputAiModel = EditText(this).apply {
            hint = "Модель ИИ (openrouter/free)"
            setText(getSavedAiModel())
        }

        layout.addView(TextView(this).apply { text = "Адрес сайта" })
        layout.addView(inputUrl)
        layout.addView(TextView(this).apply { text = "Ключ мобильного импортера"; setPadding(0, 10, 0, 0) })
        layout.addView(inputKey)
        layout.addView(TextView(this).apply { text = "Ключ ИИ (OpenRouter)"; setPadding(0, 10, 0, 0) })
        layout.addView(inputAiKey)
        layout.addView(TextView(this).apply { text = "AI Base URL"; setPadding(0, 10, 0, 0) })
        layout.addView(inputAiBase)
        layout.addView(TextView(this).apply { text = "Модель ИИ"; setPadding(0, 10, 0, 0) })
        layout.addView(inputAiModel)

        AlertDialog.Builder(this)
            .setTitle("Настройки SweetyPrint")
            .setView(scroll)
            .setPositiveButton("Сохранить") { _, _ ->
                getSharedPreferences(prefsName, MODE_PRIVATE).edit()
                    .putString("site_url", inputUrl.text.toString().trim())
                    .putString("api_key", inputKey.text.toString().trim())
                    .putString("ai_key", inputAiKey.text.toString().trim())
                    .putString("ai_base", inputAiBase.text.toString().trim())
                    .putString("ai_model", inputAiModel.text.toString().trim())
                    .apply()
                Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun getSavedSiteUrl(): String =
        getSharedPreferences(prefsName, MODE_PRIVATE).getString("site_url", "https://sweetyprint.ru") ?: "https://sweetyprint.ru"

    private fun getSavedToken(): String =
        getSharedPreferences(prefsName, MODE_PRIVATE).getString("api_key", "") ?: ""

    private fun getSavedAiKey(): String =
        getSharedPreferences(prefsName, MODE_PRIVATE).getString("ai_key", "") ?: ""

    private fun getSavedAiBase(): String =
        getSharedPreferences(prefsName, MODE_PRIVATE).getString("ai_base", "https://openrouter.ai/api/v1") ?: "https://openrouter.ai/api/v1"

    private fun getSavedAiModel(): String =
        getSharedPreferences(prefsName, MODE_PRIVATE).getString("ai_model", "openrouter/free") ?: "openrouter/free"
}

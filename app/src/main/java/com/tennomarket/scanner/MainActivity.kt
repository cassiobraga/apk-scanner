package com.tennomarket.scanner

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private val fileChooserRequestCode = 9001
    private val allowedPlatforms = setOf("pc", "ps4", "xbox", "switch")
    private val wfmBase = "https://api.warframe.market/v2"

    inner class AndroidBridge {
        @JavascriptInterface
        fun copyText(text: String) {
            runOnUiThread {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("TennoMarket", text))
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        webView.setBackgroundColor(Color.parseColor("#0f1218"))

        val settings: WebSettings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.mediaPlaybackRequiresUserGesture = false

        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                return try {
                    val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "image/*"
                    }
                    startActivityForResult(intent, fileChooserRequestCode)
                    true
                } catch (_: Exception) {
                    fileChooserCallback = null
                    false
                }
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url ?: return false
                if (url.host != "tennomarket.local") {
                    startActivity(Intent(Intent.ACTION_VIEW, url))
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return null
                if (url.host != "tennomarket.local") return null
                val path = url.path ?: "/"

                return when {
                    path == "/api/wfm/items" -> handleItemsProxy(url)
                    path.startsWith("/api/wfm/set/") -> handleSetProxy(url, path)
                    path.startsWith("/api/wfm/orders/") -> handleOrdersProxy(url, path)
                    path.startsWith("/api/wfm/stats/") -> handleStatsProxy(url, path)
                    path == "/api/wfm/contracts/catalog" -> handleContractsCatalogProxy()
                    path == "/api/wfm/contracts/search" -> handleContractsSearchProxy(url)
                    path == "/api/wf/worldstate" -> handleWorldstateProxy(url)
                    path == "/api/wf/relics" -> handleRelicsProxy()
                    path == "/api/wf/mastery-catalog" -> handleMasteryCatalogProxy()
                    path == "/api/wf/profile" -> handleProfileProxy(url)
                    else -> serveLocalAsset(path)
                }
            }
        }

        setContentView(webView)
        webView.loadUrl("https://tennomarket.local/")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == fileChooserRequestCode) {
            val cb = fileChooserCallback
            fileChooserCallback = null
            if (cb != null) {
                val res = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
                cb.onReceiveValue(res)
            }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (this::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    private fun resolvePlatform(url: Uri): String {
        val raw = (url.getQueryParameter("platform") ?: "pc").lowercase()
        return if (allowedPlatforms.contains(raw)) raw else "pc"
    }

    private fun fetchWfmJson(endpoint: String, platform: String, language: String = "en"): Pair<Int, String> {
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("Platform", platform)
            setRequestProperty("Language", language)
            setRequestProperty("User-Agent", "TennoMarketScanner/1.0")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: "{}"
            Pair(code, body)
        } finally {
            conn.disconnect()
        }
    }

    private fun jsonResponse(status: Int, jsonBody: String): WebResourceResponse {
        val reason = if (status in 200..299) "OK" else "Error"
        val headers = mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Cache-Control" to "no-store"
        )
        return WebResourceResponse(
            "application/json",
            "utf-8",
            status,
            reason,
            headers,
            ByteArrayInputStream(jsonBody.toByteArray(Charsets.UTF_8))
        )
    }

    private fun toTitleFromSlug(slug: String): String {
        return slug.split("_").filter { it.isNotEmpty() }.joinToString(" ") { w ->
            w.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase() else ch.toString() }
        }
    }

    private fun hasTag(item: JSONObject, target: String): Boolean {
        val tags = item.optJSONArray("tags") ?: return false
        for (i in 0 until tags.length()) {
            if (tags.optString(i) == target) return true
        }
        return false
    }

    private fun extractItemName(item: JSONObject, fallbackSlug: String): String {
        val en = item.optJSONObject("i18n")?.optJSONObject("en")
        val name = en?.optString("name", "") ?: ""
        return name.ifEmpty { toTitleFromSlug(fallbackSlug) }
    }

    private fun extractItemThumb(item: JSONObject): String? {
        val en = item.optJSONObject("i18n")?.optJSONObject("en") ?: return null
        val raw = en.optString("thumb", "").ifEmpty { en.optString("icon", "") }.trimStart('/')
        if (raw.isEmpty()) return null
        return if (raw.startsWith("http")) raw else "https://warframe.market/static/assets/$raw"
    }

    private fun handleItemsProxy(url: Uri): WebResourceResponse {
        return try {
            val platform = resolvePlatform(url)
            val (code, body) = fetchWfmJson("$wfmBase/items", platform, "pt")
            if (code !in 200..299) {
                return jsonResponse(code, """{"error":"Warframe Market API returned $code"}""")
            }

            val rawItems = JSONObject(body).optJSONArray("data") ?: JSONArray()
            val bySlug = HashMap<String, JSONObject>()
            for (i in 0 until rawItems.length()) {
                val obj = rawItems.optJSONObject(i) ?: continue
                val slug = obj.optString("slug", "")
                if (slug.isNotEmpty()) bySlug[slug] = obj
            }

            val partSuffixes = listOf(
                "_blueprint" to "Blueprint",
                "_neuroptics_blueprint" to "Neuroptics",
                "_chassis_blueprint" to "Chassis",
                "_systems_blueprint" to "Systems"
            )

            val wfList = ArrayList<JSONObject>()
            val wpList = ArrayList<JSONObject>()
            val modList = ArrayList<JSONObject>()
            val arcList = ArrayList<JSONObject>()
            val allList = ArrayList<JSONObject>()

            for (i in 0 until rawItems.length()) {
                val item = rawItems.optJSONObject(i) ?: continue
                val slug = item.optString("slug", "")
                if (slug.isEmpty()) continue
                val id = item.optString("id", "")
                val name = extractItemName(item, slug)
                val namePt = item.optJSONObject("i18n")?.optJSONObject("pt")?.optString("name", "")?.trim() ?: ""
                val thumb = extractItemThumb(item)

                val genericObj = JSONObject()
                genericObj.put("id", id)
                genericObj.put("slug", slug)
                genericObj.put("name", name)
                if (namePt.isNotEmpty() && !namePt.equals(name, ignoreCase = true)) {
                    genericObj.put("namePt", namePt)
                }
                item.optJSONArray("tags")?.let { genericObj.put("tags", it) }
                if (thumb != null) genericObj.put("thumb", thumb)
                if (item.has("maxRank") && !item.isNull("maxRank")) {
                    genericObj.put("maxRank", item.optInt("maxRank"))
                }
                allList.add(genericObj)

                if (slug.endsWith("_prime_set") && hasTag(item, "warframe") && hasTag(item, "set")) {
                    val prefix = slug.dropLast(4)
                    val partsArr = JSONArray()
                    for ((suffix, label) in partSuffixes) {
                        val pSlug = prefix + suffix
                        val pRaw = bySlug[pSlug] ?: continue
                        val pObj = JSONObject()
                        pObj.put("slug", pSlug)
                        pObj.put("label", label)
                        pObj.put("name", extractItemName(pRaw, pSlug))
                        extractItemThumb(pRaw)?.let { pObj.put("thumb", it) }
                        partsArr.put(pObj)
                    }
                    val wfObj = JSONObject()
                    wfObj.put("id", id)
                    wfObj.put("slug", slug)
                    wfObj.put("name", name)
                    if (thumb != null) wfObj.put("thumb", thumb)
                    wfObj.put("parts", partsArr)
                    wfList.add(wfObj)
                } else if (slug.endsWith("_prime_set") && hasTag(item, "weapon") && hasTag(item, "set")) {
                    val wpObj = JSONObject()
                    wpObj.put("id", id)
                    wpObj.put("slug", slug)
                    wpObj.put("name", name)
                    if (thumb != null) wpObj.put("thumb", thumb)
                    wpList.add(wpObj)
                } else if (slug.startsWith("primed_") && hasTag(item, "mod")) {
                    val modObj = JSONObject()
                    modObj.put("id", id)
                    modObj.put("slug", slug)
                    modObj.put("name", name)
                    if (thumb != null) modObj.put("thumb", thumb)
                    modObj.put("maxRank", if (item.has("maxRank") && !item.isNull("maxRank")) item.optInt("maxRank", 10) else 10)
                    modList.add(modObj)
                } else if (hasTag(item, "arcane_enhancement")) {
                    val arcObj = JSONObject()
                    arcObj.put("id", id)
                    arcObj.put("slug", slug)
                    arcObj.put("name", name)
                    if (thumb != null) arcObj.put("thumb", thumb)
                    arcObj.put("maxRank", if (item.has("maxRank") && !item.isNull("maxRank")) item.optInt("maxRank", 5) else 5)
                    arcList.add(arcObj)
                }
            }

            wfList.sortBy { it.optString("name") }
            wpList.sortBy { it.optString("name") }
            modList.sortBy { it.optString("name") }
            arcList.sortBy { it.optString("name") }
            allList.sortBy { it.optString("name") }

            val out = JSONObject()
            out.put("items", JSONArray(wfList))
            out.put("primeWeapons", JSONArray(wpList))
            out.put("primedMods", JSONArray(modList))
            out.put("arcanes", JSONArray(arcList))
            out.put("allItems", JSONArray(allList))
            jsonResponse(200, out.toString())
        } catch (e: Exception) {
            jsonResponse(500, JSONObject().put("error", e.message ?: "Failed to fetch items").toString())
        }
    }

    private fun handleSetProxy(url: Uri, path: String): WebResourceResponse {
        return try {
            val slug = path.removePrefix("/api/wfm/set/").replace(Regex("[^a-zA-Z0-9_]"), "")
            val platform = resolvePlatform(url)
            val (code, body) = fetchWfmJson("$wfmBase/item/$slug/set", platform)
            if (code !in 200..299) {
                return jsonResponse(code, """{"error":"Warframe Market API returned $code"}""")
            }

            val allItems = JSONObject(body).optJSONObject("data")?.optJSONArray("items") ?: JSONArray()
            var rootBase = ""
            for (i in 0 until allItems.length()) {
                val it = allItems.optJSONObject(i) ?: continue
                if (it.optBoolean("setRoot", false)) {
                    rootBase = extractItemName(it, slug).replace(Regex("\\s+Set$", RegexOption.IGNORE_CASE), "").trim()
                    break
                }
            }

            val partsList = ArrayList<JSONObject>()
            for (i in 0 until allItems.length()) {
                val it = allItems.optJSONObject(i) ?: continue
                val pSlug = it.optString("slug", "")
                if (it.optBoolean("setRoot", false) || pSlug == slug || pSlug.isEmpty()) continue
                val fullName = extractItemName(it, pSlug)
                var label = fullName
                if (rootBase.isNotEmpty() && fullName.startsWith(rootBase, ignoreCase = true)) {
                    val stripped = fullName.substring(rootBase.length).trim()
                    if (stripped.isNotEmpty()) label = stripped
                }
                val qty = it.optInt("quantityInSet", 1).let { q -> if (q > 0) q else 1 }
                val pObj = JSONObject()
                pObj.put("slug", pSlug)
                pObj.put("label", label)
                pObj.put("name", fullName)
                pObj.put("quantity", qty)
                extractItemThumb(it)?.let { pObj.put("thumb", it) }
                partsList.add(pObj)
            }
            partsList.sortBy { it.optString("label") }

            val out = JSONObject()
            out.put("parts", JSONArray(partsList))
            jsonResponse(200, out.toString())
        } catch (e: Exception) {
            jsonResponse(500, JSONObject().put("error", e.message ?: "Failed to fetch set parts").toString())
        }
    }

    private fun handleOrdersProxy(url: Uri, path: String): WebResourceResponse {
        return try {
            val slug = path.removePrefix("/api/wfm/orders/").replace(Regex("[^a-zA-Z0-9_]"), "")
            val platform = resolvePlatform(url)
            val (code, body) = fetchWfmJson("$wfmBase/orders/item/$slug", platform)
            if (code !in 200..299) {
                return jsonResponse(code, """{"error":"Warframe Market API returned $code"}""")
            }

            val rawOrders = JSONObject(body).optJSONArray("data") ?: JSONArray()
            val filtered = JSONArray()
            for (i in 0 until rawOrders.length()) {
                val o = rawOrders.optJSONObject(i) ?: continue
                val visible = o.optBoolean("visible", false)
                val status = o.optJSONObject("user")?.optString("status", "")
                val hasPlat = o.has("platinum") && !o.isNull("platinum")
                if (visible && status == "ingame" && hasPlat) {
                    filtered.put(o)
                }
            }

            val out = JSONObject()
            out.put("orders", filtered)
            jsonResponse(200, out.toString())
        } catch (e: Exception) {
            jsonResponse(500, JSONObject().put("error", e.message ?: "Failed to fetch orders").toString())
        }
    }

    private fun handleWorldstateProxy(url: Uri): WebResourceResponse {
        return try {
            val platform = resolvePlatform(url)
            val (code, body) = fetchWfmJson("https://api.warframestat.us/$platform/", platform)
            if (code !in 200..299) return jsonResponse(code, """{"error":"WarframeStat returned $code"}""")
            val d = JSONObject(body)
            val out = JSONObject()
            for (k in listOf("timestamp", "cetusCycle", "vallisCycle", "cambionCycle", "duviriCycle", "zarimanCycle", "earthCycle", "arbitration", "sortie", "archonHunt", "voidTrader", "vaultTrader", "nightwave")) {
                if (d.has(k)) out.put(k, d.opt(k))
            }
            out.put("fissures", d.optJSONArray("fissures") ?: JSONArray())
            val news = d.optJSONArray("news") ?: JSONArray()
            val topNews = JSONArray()
            for (i in 0 until minOf(8, news.length())) topNews.put(news.get(i))
            out.put("news", topNews)
            jsonResponse(200, out.toString())
        } catch (e: Exception) {
            jsonResponse(500, JSONObject().put("error", e.message ?: "Failed to fetch worldstate").toString())
        }
    }

    private fun handleRelicsProxy(): WebResourceResponse {
        return try {
            val (code, body) = fetchWfmJson("https://drops.warframestat.us/data/relics.json", "pc")
            if (code !in 200..299) return jsonResponse(code, """{"error":"Drops API returned $code"}""")
            val vaultMap = HashMap<String, Boolean>()
            val relicImgMap = HashMap<String, String>()
            val itemImgMap = HashMap<String, String>()
            try {
                val (ic, ib) = fetchWfmJson("https://api.warframestat.us/items/?language=en&only=name,category,vaulted,imageName", "pc")
                if (ic in 200..299) {
                    val arr = JSONArray(ib)
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val imgName = o.optString("imageName", "").trim()
                        val imgUrl = if (imgName.isNotEmpty()) "https://cdn.warframestat.us/img/${Uri.encode(imgName)}" else ""
                        val itemName = o.optString("name", "").trim()
                        if (itemName.isNotEmpty() && imgUrl.isNotEmpty()) {
                            itemImgMap.putIfAbsent(itemName.lowercase(), imgUrl)
                        }
                        if (o.optString("category") == "Relics" && itemName.isNotEmpty()) {
                            val n = itemName.replace(Regex("\\s+Intact$", RegexOption.IGNORE_CASE), "").trim().lowercase()
                            vaultMap[n] = o.optBoolean("vaulted", false)
                            if (imgUrl.isNotEmpty()) relicImgMap.putIfAbsent(n, imgUrl)
                        }
                    }
                }
            } catch (_: Exception) {}

            val raw = JSONObject(body).optJSONArray("relics") ?: JSONArray()
            val list = ArrayList<JSONObject>()
            for (i in 0 until raw.length()) {
                val r = raw.optJSONObject(i) ?: continue
                if (r.optString("state") != "Intact") continue
                val tier = r.optString("tier", "")
                val rName = r.optString("relicName", "")
                if (tier.isEmpty() || rName.isEmpty()) continue
                val fullName = "$tier $rName"
                val key = fullName.lowercase()
                val obj = JSONObject()
                obj.put("tier", tier)
                obj.put("relicName", rName)
                obj.put("name", fullName)
                obj.put("vaulted", vaultMap[key] ?: false)
                relicImgMap[key]?.let { obj.put("imageUrl", it) }
                val rwOut = JSONArray()
                val rws = r.optJSONArray("rewards") ?: JSONArray()
                for (j in 0 until rws.length()) {
                    val rw = rws.optJSONObject(j) ?: continue
                    val rwName = rw.optString("itemName", "")
                    val rwObj = JSONObject()
                        .put("itemName", rwName)
                        .put("rarity", rw.optString("rarity", "Common"))
                        .put("chance", rw.optDouble("chance", 0.0))
                    val lowRw = rwName.lowercase()
                    val rwImg = itemImgMap[lowRw]
                        ?: if (lowRw.contains(" prime ")) itemImgMap[lowRw.substringBefore(" prime ") + " prime"] else null
                    if (rwImg != null) rwObj.put("imageUrl", rwImg)
                    rwOut.put(rwObj)
                }
                obj.put("rewards", rwOut)
                list.add(obj)
            }
            list.sortBy { it.optString("name") }
            jsonResponse(200, JSONObject().put("relics", JSONArray(list)).toString())
        } catch (e: Exception) {
            jsonResponse(500, JSONObject().put("error", e.message ?: "Failed to fetch relics").toString())
        }
    }

    private fun handleMasteryCatalogProxy(): WebResourceResponse {
        return try {
            val (code, body) = fetchWfmJson("https://api.warframestat.us/items/?language=en&only=uniqueName,name,category,type,masterable,tradable,vaulted,masteryReq,imageName", "pc")
            if (code !in 200..299) return jsonResponse(code, """{"error":"Items API returned $code"}""")
            val raw = JSONArray(body)
            val seen = HashSet<String>()
            val list = ArrayList<JSONObject>()
            for (i in 0 until raw.length()) {
                val it = raw.optJSONObject(i) ?: continue
                if (!it.optBoolean("masterable", false)) continue
                val uName = it.optString("uniqueName", "")
                val name = it.optString("name", "")
                if (uName.isEmpty() || name.isEmpty() || !seen.add(uName)) continue
                val imgName = it.optString("imageName", "").trim()
                val obj = JSONObject()
                    .put("uniqueName", uName)
                    .put("name", name)
                    .put("category", it.optString("category", "Misc"))
                    .put("type", it.optString("type", ""))
                    .put("tradable", it.optBoolean("tradable", false))
                    .put("vaulted", it.optBoolean("vaulted", false))
                    .put("masteryReq", it.optInt("masteryReq", 0))
                if (imgName.isNotEmpty()) {
                    obj.put("imageUrl", "https://cdn.warframestat.us/img/${Uri.encode(imgName)}")
                }
                list.add(obj)
            }
            list.sortBy { it.optString("name") }
            jsonResponse(200, JSONObject().put("items", JSONArray(list)).toString())
        } catch (e: Exception) {
            jsonResponse(500, JSONObject().put("error", e.message ?: "Failed to fetch mastery catalog").toString())
        }
    }

    private fun handleProfileProxy(url: Uri): WebResourceResponse {
        return try {
            val playerId = (url.getQueryParameter("playerId") ?: "").replace(Regex("[^a-zA-Z0-9]"), "")
            if (playerId.isEmpty()) return jsonResponse(400, """{"error":"Missing playerId"}""")
            val platform = resolvePlatform(url)
            val sub = when (platform) {
                "ps4" -> "api-ps4"
                "xbox" -> "api-xb1"
                "switch" -> "api-swi"
                else -> "api"
            }
            val (code, body) = fetchWfmJson("https://$sub.warframe.com/cdn/getProfileViewingData.php?playerId=$playerId", platform)
            if (code !in 200..299) return jsonResponse(code, """{"error":"Profile API returned $code"}""")
            val first = JSONObject(body).optJSONArray("Results")?.optJSONObject(0)
                ?: return jsonResponse(404, """{"error":"Perfil nao encontrado"}""")
            val xpRaw = first.optJSONObject("LoadOutInventory")?.optJSONArray("XPInfo") ?: JSONArray()
            val xpArr = JSONArray()
            for (i in 0 until xpRaw.length()) {
                val e = xpRaw.optJSONObject(i) ?: continue
                val t = e.optString("ItemType", "")
                val xp = e.optLong("XP", 0)
                if (t.isNotEmpty() && xp > 0) {
                    xpArr.put(JSONObject().put("itemType", t).put("xp", xp))
                }
            }
            val out = JSONObject()
                .put("displayName", first.optString("DisplayName", ""))
                .put("playerLevel", first.optInt("PlayerLevel", 0))
                .put("xpEntries", xpArr)
            jsonResponse(200, out.toString())
        } catch (e: Exception) {
            jsonResponse(500, JSONObject().put("error", e.message ?: "Failed to fetch profile").toString())
        }
    }

    private fun handleStatsProxy(url: Uri, path: String): WebResourceResponse {
        return try {
            val slug = path.removePrefix("/api/wfm/stats/").replace(Regex("[^a-zA-Z0-9_]"), "")
            val platform = resolvePlatform(url)
            val (code, body) = fetchWfmJson("https://api.warframe.market/v1/items/$slug/statistics", platform)
            if (code !in 200..299) return jsonResponse(code, """{"error":"Stats API returned $code"}""")
            val closed = JSONObject(body).optJSONObject("payload")?.optJSONObject("statistics_closed")
            val out = JSONObject()
                .put("hours48", closed?.optJSONArray("48hours") ?: JSONArray())
                .put("days90", closed?.optJSONArray("90days") ?: JSONArray())
            jsonResponse(200, out.toString())
        } catch (e: Exception) {
            jsonResponse(500, JSONObject().put("error", e.message ?: "Failed to fetch statistics").toString())
        }
    }

    private fun mapContractCatalogList(rawJson: String): JSONArray {
        val data = JSONObject(rawJson).optJSONArray("data") ?: JSONArray()
        val list = ArrayList<JSONObject>()
        for (i in 0 until data.length()) {
            val x = data.optJSONObject(i) ?: continue
            val slug = x.optString("slug", "")
            val name = x.optJSONObject("i18n")?.optJSONObject("en")?.optString("name", "").orEmpty().ifEmpty { slug }
            val obj = JSONObject().put("slug", slug).put("name", name)
            extractItemThumb(x)?.let { obj.put("thumb", it) }
            if (x.has("group")) obj.put("group", x.optString("group"))
            if (x.has("rivenType")) obj.put("rivenType", x.optString("rivenType"))
            if (x.has("disposition") && !x.isNull("disposition")) obj.put("disposition", x.optDouble("disposition"))
            if (x.has("reqMasteryRank") && !x.isNull("reqMasteryRank")) obj.put("reqMasteryRank", x.optInt("reqMasteryRank"))
            if (x.has("units")) obj.put("units", x.optString("units"))
            list.add(obj)
        }
        list.sortBy { it.optString("name") }
        return JSONArray(list)
    }

    private fun handleContractsCatalogProxy(): WebResourceResponse {
        return try {
            val (_, rw) = fetchWfmJson("$wfmBase/riven/weapons", "pc")
            val (_, ra) = fetchWfmJson("$wfmBase/riven/attributes", "pc")
            val (_, lw) = fetchWfmJson("$wfmBase/lich/weapons", "pc")
            val (_, sw) = fetchWfmJson("$wfmBase/sister/weapons", "pc")
            val out = JSONObject()
                .put("rivenWeapons", mapContractCatalogList(rw))
                .put("rivenAttributes", mapContractCatalogList(ra))
                .put("lichWeapons", mapContractCatalogList(lw))
                .put("sisterWeapons", mapContractCatalogList(sw))
            jsonResponse(200, out.toString())
        } catch (e: Exception) {
            jsonResponse(500, JSONObject().put("error", e.message ?: "Failed to fetch contracts catalog").toString())
        }
    }

    private fun handleContractsSearchProxy(url: Uri): WebResourceResponse {
        return try {
            val platform = resolvePlatform(url)
            val q = url.encodedQuery ?: "type=riven&sort_by=price_asc"
            val (code, body) = fetchWfmJson("https://api.warframe.market/v1/auctions/search?$q", platform)
            if (code !in 200..299) return jsonResponse(code, """{"error":"Auctions API returned $code"}""")
            val raw = JSONObject(body).optJSONObject("payload")?.optJSONArray("auctions") ?: JSONArray()
            val arr = JSONArray()
            for (i in 0 until minOf(60, raw.length())) arr.put(raw.get(i))
            jsonResponse(200, JSONObject().put("auctions", arr).toString())
        } catch (e: Exception) {
            jsonResponse(500, JSONObject().put("error", e.message ?: "Failed to search auctions").toString())
        }
    }

    private fun serveLocalAsset(rawPath: String): WebResourceResponse {
        val clean = rawPath.trimStart('/').ifEmpty { "index.html" }
        val targetPath = try {
            assets.open("web/$clean").close()
            "web/$clean"
        } catch (_: Exception) {
            if (!clean.contains(".")) "web/index.html" else return WebResourceResponse(
                "text/plain",
                "utf-8",
                404,
                "Not Found",
                emptyMap(),
                ByteArrayInputStream("Not Found".toByteArray())
            )
        }

        val mime = when {
            targetPath.endsWith(".html") -> "text/html"
            targetPath.endsWith(".js") || targetPath.endsWith(".mjs") -> "application/javascript"
            targetPath.endsWith(".css") -> "text/css"
            targetPath.endsWith(".json") -> "application/json"
            targetPath.endsWith(".svg") -> "image/svg+xml"
            targetPath.endsWith(".png") -> "image/png"
            targetPath.endsWith(".jpg") || targetPath.endsWith(".jpeg") -> "image/jpeg"
            targetPath.endsWith(".ico") -> "image/x-icon"
            else -> "application/octet-stream"
        }

        val stream = assets.open(targetPath)
        return WebResourceResponse(mime, "utf-8", 200, "OK", emptyMap(), stream)
    }
}

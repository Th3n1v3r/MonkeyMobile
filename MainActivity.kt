package com.monkeymobile

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.*
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlin.concurrent.thread

// ---------- Modelo ----------
class Script(val id: String, var code: String, var enabled: Boolean) {
    fun m() = parseMeta(code)
    fun name() = m()["name"]?.firstOrNull() ?: "Sin nombre"
}

fun parseMeta(code: String): Map<String, List<String>> {
    val m = LinkedHashMap<String, MutableList<String>>()
    val s = code.indexOf("==UserScript==")
    val e = code.indexOf("==/UserScript==")
    if (s < 0 || e < s) return m
    val re = Regex("^\\s*//\\s*@(\\S+)\\s*(.*)$")
    code.substring(s, e).lines().forEach { l ->
        re.find(l)?.let { m.getOrPut(it.groupValues[1]) { mutableListOf() }.add(it.groupValues[2].trim()) }
    }
    return m
}

fun toRegex(p: String): Regex? = try {
    if (p == "<all_urls>" || p == "*") Regex(".*")
    else if (p.length > 2 && p.startsWith("/") && p.endsWith("/")) Regex(p.substring(1, p.length - 1))
    else {
        val sb = StringBuilder()
        for (c in p) when {
            c == '*' -> sb.append(".*")
            ".\\+?^\$|(){}[]".indexOf(c) >= 0 -> sb.append('\\').append(c)
            else -> sb.append(c)
        }
        Regex(sb.toString().replace("://.*\\.", "://(?:.*\\.)?"))
    }
} catch (e: Exception) { null }

fun urlMatches(s: Script, url: String): Boolean {
    val m = s.m()
    val inc = m["match"].orEmpty() + m["include"].orEmpty()
    val exc = m["exclude"].orEmpty() + m["exclude-match"].orEmpty()
    return inc.any { toRegex(it)?.matches(url) == true } && exc.none { toRegex(it)?.matches(url) == true }
}

class Store(ctx: Context) {
    private val sp = ctx.getSharedPreferences("ms", 0)
    val list = mutableListOf<Script>()
    init {
        try {
            val a = JSONArray(sp.getString("scripts", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                list.add(Script(o.getString("id"), o.getString("code"), o.optBoolean("on", true)))
            }
        } catch (e: Exception) { }
    }
    fun save() {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("code", it.code).put("on", it.enabled)) }
        sp.edit().putString("scripts", a.toString()).apply()
    }
    fun install(code: String) = put(code).second
    fun put(code: String): Pair<Script, Boolean> {
        val m = parseMeta(code)
        val n = m["name"]?.firstOrNull(); val ns = m["namespace"]?.firstOrNull()
        val ex = list.find { val x = it.m(); x["name"]?.firstOrNull() == n && x["namespace"]?.firstOrNull() == ns }
        val s = ex ?: Script(UUID.randomUUID().toString(), code, true)
        if (ex != null) ex.code = code else list.add(s)
        save()
        return s to (ex != null)
    }
}

// ---------- API GM_* en JavaScript ----------
val PRELUDE = """
var unsafeWindow=window,cbn=0;window.__msCb=window.__msCb||{};
function GM_getValue(k,d){var s=B.get(_t,_i,k);if(s===null)return d;try{return JSON.parse(s)}catch(e){return d}}
function GM_setValue(k,v){B.set(_t,_i,k,JSON.stringify(v))}
function GM_deleteValue(k){B.del(_t,_i,k)}
function GM_listValues(){return JSON.parse(B.keys(_t,_i))}
function GM_addStyle(c){var s=document.createElement('style');s.textContent=c;(document.head||document.documentElement).appendChild(s);return s}
function GM_log(){console.log.apply(console,arguments)}
function GM_setClipboard(t){B.clip(_t,String(t))}
function GM_notification(a,b){var o=typeof a==='object'?a:{text:a,title:b};B.msg(_t,(o.title?o.title+': ':'')+(o.text||''))}
function GM_openInTab(u){B.tab(_t,String(u))}
function GM_registerMenuCommand(){}
function GM_xmlhttpRequest(d){var id='x'+(++cbn)+Math.random();window.__msCb[id]=function(r){delete window.__msCb[id];if(r.error){r.statusText=r.error;if(d.onerror)d.onerror(r);return}r.readyState=4;try{r.response=d.responseType==='json'?JSON.parse(r.responseText):r.responseText}catch(e){r.response=null}if(d.onload)d.onload(r);if(d.onloadend)d.onloadend(r)};B.xhr(_t,JSON.stringify({url:new URL(d.url,location.href).href,method:d.method,headers:d.headers||{},data:d.data==null?'':String(d.data),timeout:d.timeout||0}),id);return{abort:function(){}}}
var GM={info:GM_info,getValue:function(k,d){return Promise.resolve(GM_getValue(k,d))},setValue:function(k,v){return Promise.resolve(GM_setValue(k,v))},deleteValue:function(k){return Promise.resolve(GM_deleteValue(k))},listValues:function(){return Promise.resolve(GM_listValues())},addStyle:function(c){return Promise.resolve(GM_addStyle(c))},setClipboard:GM_setClipboard,notification:GM_notification,openInTab:GM_openInTab,registerMenuCommand:GM_registerMenuCommand,xmlHttpRequest:function(d){return new Promise(function(ok,no){d.onload=ok;d.onerror=no;GM_xmlhttpRequest(d)})}};
"""

val TEMPLATE = """// ==UserScript==
// @name         Mi script
// @namespace    monkeymobile
// @version      1.0
// @description  Ejemplo
// @match        https://*/*
// @grant        none
// ==/UserScript==

(function() {
    'use strict';
    console.log('Hola desde MonkeyMobile');
})();
"""

// ---------- Actividad ----------
class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var bar: EditText
    private lateinit var prog: ProgressBar
    private lateinit var store: Store
    private lateinit var gm: SharedPreferences
    private lateinit var req: SharedPreferences
    private lateinit var ua: String
    private val token = UUID.randomUUID().toString()
    private var early = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        store = Store(this); gm = getSharedPreferences("gm", 0); req = getSharedPreferences("req", 0)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(this).apply { setBackgroundColor(Color.parseColor("#212121")); setPadding(8, 8, 8, 8) }
        bar = EditText(this).apply {
            hint = "Buscar o escribir URL"; setSingleLine(); setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setOnEditorActionListener { _, _, _ -> go(text.toString()); true }
        }
        top.addView(bar, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(Button(this).apply { text = "⟳"; setOnClickListener { web.reload() } })
        top.addView(Button(this).apply { text = "☰"; setOnClickListener { menu() } })
        prog = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        web = WebView(this)
        root.addView(top, LinearLayout.LayoutParams(-1, -2))
        root.addView(prog, LinearLayout.LayoutParams(-1, 8))
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            useWideViewPort = true; loadWithOverviewMode = true
            setSupportZoom(true); builtInZoomControls = true; displayZoomControls = false
        }
        ua = web.settings.userAgentString
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(Bridge(), "__msB")

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                val u = r.url
                if (u.path?.endsWith(".user.js") == true) { askInstall(u.toString()); return true }
                if (u.scheme != "http" && u.scheme != "https" && u.scheme != "file" && u.scheme != "about") {
                    try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (e: Exception) { }
                    return true
                }
                return false
            }
            override fun onPageStarted(v: WebView, u: String, f: Bitmap?) { early = false; bar.setText(u); inject(u) }
            override fun onPageFinished(v: WebView, u: String) { inject(u) }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView, p: Int) {
                prog.progress = p; prog.visibility = if (p < 100) View.VISIBLE else View.GONE
                if (!early && p >= 15) { early = true; v.url?.let { inject(it) } }
            }
            override fun onJsAlert(v: WebView, url: String, msg: String, r: JsResult): Boolean {
                AlertDialog.Builder(this@MainActivity).setMessage(msg)
                    .setPositiveButton("OK") { _, _ -> r.confirm() }.setOnCancelListener { r.cancel() }.show()
                return true
            }
            override fun onJsConfirm(v: WebView, url: String, msg: String, r: JsResult): Boolean {
                AlertDialog.Builder(this@MainActivity).setMessage(msg)
                    .setPositiveButton("OK") { _, _ -> r.confirm() }
                    .setNegativeButton("Cancelar") { _, _ -> r.cancel() }.setOnCancelListener { r.cancel() }.show()
                return true
            }
        }
        val d = intent?.data
        go(d?.toString() ?: "https://greasyfork.org/es/scripts")
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); i.data?.let { go(it.toString()) } }
    @Suppress("DEPRECATION")
    override fun onBackPressed() { if (web.canGoBack()) web.goBack() else super.onBackPressed() }

    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun go(s: String) {
        val t = s.trim(); if (t.isEmpty()) return
        val u = when {
            t.contains("://") -> t
            t.contains(" ") || !t.contains(".") -> "https://www.google.com/search?q=" + Uri.encode(t)
            else -> "https://$t"
        }
        if (u.substringBefore("?").endsWith(".user.js")) askInstall(u) else web.loadUrl(u)
        web.requestFocus()
    }

    private fun fetch(u: String): String {
        val c = URL(if (u.startsWith("//")) "https:$u" else u).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", ua); c.connectTimeout = 20000; c.readTimeout = 30000
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    // ---------- Inyección ----------
    private fun inject(u: String) {
        store.list.filter { it.enabled && urlMatches(it, u) }.forEach { web.evaluateJavascript(wrap(it), null) }
    }

    private fun wrap(s: Script): String {
        val m = s.m()
        val info = JSONObject().put("scriptHandler", "MonkeyMobile").put("version", "1.0").put(
            "script", JSONObject().put("name", s.name()).put("version", m["version"]?.firstOrNull() ?: "")
                .put("namespace", m["namespace"]?.firstOrNull() ?: "").put("description", m["description"]?.firstOrNull() ?: "")
        )
        val libs = m["require"].orEmpty().joinToString("\n") { req.getString(it, "") ?: "" }
        val start = m["run-at"]?.firstOrNull() == "document-start"
        val timing = if (start) "__run();"
        else "if(document.readyState===\"loading\")document.addEventListener(\"DOMContentLoaded\",__run);else __run();"
        return "(function(){var _t=${JSONObject.quote(token)},_i=${JSONObject.quote(s.id)},B=window.__msB;" +
            "if(window[\"__ms_\"+_i])return;window[\"__ms_\"+_i]=1;var GM_info=$info;" + PRELUDE +
            "var __run=function(){try{\n$libs\n${s.code}\n}catch(e){console.error(\"[MonkeyMobile]\",e)}};" + timing + "})();"
    }

    // ---------- Puente GM ----------
    inner class Bridge {
        private fun ok(t: String) = t == token
        @JavascriptInterface fun get(t: String, i: String, k: String): String? = if (ok(t)) gm.getString("$i|$k", null) else null
        @JavascriptInterface fun set(t: String, i: String, k: String, v: String) { if (ok(t)) gm.edit().putString("$i|$k", v).apply() }
        @JavascriptInterface fun del(t: String, i: String, k: String) { if (ok(t)) gm.edit().remove("$i|$k").apply() }
        @JavascriptInterface fun keys(t: String, i: String): String =
            if (!ok(t)) "[]" else JSONArray(gm.all.keys.filter { it.startsWith("$i|") }.map { it.substring(i.length + 1) }).toString()
        @JavascriptInterface fun clip(t: String, s: String) {
            if (ok(t)) runOnUiThread { (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("ms", s)); say("Copiado") }
        }
        @JavascriptInterface fun msg(t: String, s: String) { if (ok(t)) runOnUiThread { say(s) } }
        @JavascriptInterface fun tab(t: String, u: String) { if (ok(t) && u.startsWith("http")) runOnUiThread { web.loadUrl(u) } }
        @JavascriptInterface fun xhr(t: String, reqJson: String, cb: String) {
            if (!ok(t)) return
            thread {
                val out = JSONObject()
                try {
                    val r = JSONObject(reqJson); val url = r.getString("url")
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.requestMethod = r.optString("method", "GET").uppercase()
                    c.connectTimeout = 20000
                    c.readTimeout = r.optInt("timeout", 0).let { if (it > 0) it else 60000 }
                    r.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> c.setRequestProperty(k, h.getString(k)) } }
                    if (c.getRequestProperty("User-Agent") == null) c.setRequestProperty("User-Agent", ua)
                    val cm = CookieManager.getInstance()
                    cm.getCookie(url)?.let { if (c.getRequestProperty("Cookie") == null) c.setRequestProperty("Cookie", it) }
                    val body = r.optString("data", "")
                    if (body.isNotEmpty() && c.requestMethod != "GET") { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
                    val code = c.responseCode
                    val st = if (code >= 400) c.errorStream else c.inputStream
                    val text = st?.bufferedReader()?.use { it.readText() } ?: ""
                    c.headerFields["Set-Cookie"]?.forEach { cm.setCookie(url, it) }
                    out.put("status", code).put("statusText", c.responseMessage ?: "").put("responseText", text)
                        .put("finalUrl", c.url.toString())
                        .put("responseHeaders", c.headerFields.filter { it.key != null }.entries
                            .joinToString("\r\n") { "${it.key}: ${it.value.joinToString(", ")}" })
                } catch (e: Exception) { out.put("error", e.toString()) }
                val q = JSONObject.quote(cb)
                web.post { web.evaluateJavascript("window.__msCb&&window.__msCb[$q]&&window.__msCb[$q]($out)", null) }
            }
        }
    }

    // ---------- Interfaz ----------
    private fun menu() {
        val items = arrayOf("Scripts (${store.list.size})", "Nuevo script", "Instalar desde URL", "Exportar todos (backup)", "Importar scripts", "Ir a Greasy Fork", "Recargar")
        AlertDialog.Builder(this).setItems(items) { _, w ->
            when (w) { 0 -> scripts(); 1 -> edit(null); 2 -> askUrl(); 3 -> exportAll(); 4 -> pickFiles(); 5 -> go("https://greasyfork.org/es/scripts"); 6 -> web.reload() }
        }.show()
    }

    private fun scripts() {
        if (store.list.isEmpty()) { say("No hay scripts. Instala uno de Greasy Fork o crea uno nuevo."); return }
        val names = store.list.map { (if (it.enabled) "✅ " else "⛔ ") + it.name() }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Scripts").setItems(names) { _, i -> options(store.list[i]) }.show()
    }

    private fun options(s: Script) {
        AlertDialog.Builder(this).setTitle(s.name())
            .setItems(arrayOf(if (s.enabled) "Desactivar" else "Activar", "Editar", "Exportar (.user.js)", "Eliminar")) { _, w ->
                when (w) {
                    0 -> { s.enabled = !s.enabled; store.save(); say(if (s.enabled) "Activado" else "Desactivado") }
                    1 -> edit(s)
                    2 -> saveAs(s.name().replace(Regex("[^A-Za-z0-9._-]+"), "_") + ".user.js", "text/javascript", s.code)
                    3 -> AlertDialog.Builder(this).setMessage("¿Eliminar \"${s.name()}\"?")
                        .setPositiveButton("Eliminar") { _, _ ->
                            store.list.remove(s); store.save()
                            val e = gm.edit(); gm.all.keys.filter { it.startsWith(s.id + "|") }.forEach { e.remove(it) }; e.apply()
                        }.setNegativeButton("Cancelar", null).show()
                }
            }.show()
    }

    private fun edit(s: Script?) {
        val et = EditText(this).apply {
            setText(s?.code ?: TEMPLATE); typeface = Typeface.MONOSPACE; textSize = 12f; gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 12; maxLines = 20
        }
        AlertDialog.Builder(this).setTitle(if (s == null) "Nuevo script" else s.name()).setView(et)
            .setPositiveButton("Guardar") { _, _ ->
                val c = et.text.toString()
                if (parseMeta(c).isEmpty()) say("Falta el bloque ==UserScript==")
                else prepare(c) { if (s != null) { s.code = c; store.save() } else store.install(c); say("Guardado") }
            }.setNegativeButton("Cancelar", null).show()
    }

    // ---------- Exportar / importar ----------
    private var pendingExport: String? = null

    private fun backupJson(): String {
        val a = JSONArray()
        store.list.forEach { sc ->
            val vals = JSONObject()
            for ((k, v) in gm.all) if (k.startsWith(sc.id + "|")) vals.put(k.substring(sc.id.length + 1), v.toString())
            a.put(JSONObject().put("code", sc.code).put("on", sc.enabled).put("values", vals))
        }
        return JSONObject().put("monkeymobile", 1).put("scripts", a).toString(2)
    }

    @Suppress("DEPRECATION")
    private fun saveAs(name: String, mime: String, data: String) {
        pendingExport = data
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mime).putExtra(Intent.EXTRA_TITLE, name), 1)
    }

    private fun exportAll() {
        if (store.list.isEmpty()) say("No hay scripts para exportar")
        else saveAs("monkeymobile-backup.json", "application/json", backupJson())
    }

    @Suppress("DEPRECATION")
    private fun pickFiles() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 2)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(rc: Int, res: Int, d: Intent?) {
        super.onActivityResult(rc, res, d)
        if (res != RESULT_OK || d == null) return
        if (rc == 1) {
            val u = d.data ?: return
            val data = pendingExport ?: return
            pendingExport = null
            thread {
                try {
                    contentResolver.openOutputStream(u, "wt")!!.use { it.write(data.toByteArray()) }
                    runOnUiThread { say("Exportado correctamente") }
                } catch (e: Exception) { runOnUiThread { say("Error al exportar: ${e.message}") } }
            }
        } else if (rc == 2) {
            val uris = mutableListOf<Uri>()
            d.data?.let { uris.add(it) }
            d.clipData?.let { c -> for (i in 0 until c.itemCount) uris.add(c.getItemAt(i).uri) }
            importFiles(uris.distinct())
        }
    }

    // Acepta backups .json y scripts sueltos (.user.js / .js), uno o varios
    private fun importFiles(uris: List<Uri>) {
        say("Importando…")
        thread {
            var bad = 0
            val pend = mutableListOf<Pair<String, JSONObject?>>()
            for (u in uris) try {
                val t = contentResolver.openInputStream(u)!!.bufferedReader().use { it.readText() }
                if (t.trimStart().startsWith("{")) {
                    val a = JSONObject(t).getJSONArray("scripts")
                    for (i in 0 until a.length()) pend.add(a.getJSONObject(i).getString("code") to a.getJSONObject(i))
                } else if (parseMeta(t).isNotEmpty()) pend.add(t to null) else bad++
            } catch (e: Exception) { bad++ }
            pend.forEach { (code, _) ->
                parseMeta(code)["require"].orEmpty().forEach { r ->
                    if (req.getString(r, null) == null) try { req.edit().putString(r, fetch(r)).apply() } catch (e: Exception) { }
                }
            }
            runOnUiThread {
                var nuevos = 0; var actualizados = 0
                pend.forEach { (code, o) ->
                    val (sc, upd) = store.put(code)
                    if (upd) actualizados++ else nuevos++
                    if (o != null) {
                        sc.enabled = o.optBoolean("on", true)
                        o.optJSONObject("values")?.let { v ->
                            val e = gm.edit(); v.keys().forEach { k -> e.putString(sc.id + "|" + k, v.getString(k)) }; e.apply()
                        }
                    }
                }
                store.save()
                say("Importados: $nuevos nuevos, $actualizados actualizados, $bad inválidos")
            }
        }
    }

    private fun askUrl() {
        val et = EditText(this).apply { hint = "https://.../script.user.js"; setSingleLine() }
        AlertDialog.Builder(this).setTitle("Instalar desde URL").setView(et)
            .setPositiveButton("Descargar") { _, _ -> askInstall(et.text.toString().trim()) }
            .setNegativeButton("Cancelar", null).show()
    }

    // Descarga los @require antes de guardar
    private fun prepare(code: String, done: () -> Unit) {
        thread {
            parseMeta(code)["require"].orEmpty().forEach { r ->
                if (req.getString(r, null) == null) try { req.edit().putString(r, fetch(r)).apply() }
                catch (e: Exception) { runOnUiThread { say("No se pudo bajar $r") } }
            }
            runOnUiThread { done() }
        }
    }

    private fun askInstall(u: String) {
        say("Descargando script…")
        thread {
            try {
                val code = fetch(u); val m = parseMeta(code)
                runOnUiThread {
                    if (m.isEmpty()) say("No es un userscript válido")
                    else AlertDialog.Builder(this).setTitle("Instalar script")
                        .setMessage((m["name"]?.firstOrNull() ?: "Sin nombre") + " " + (m["version"]?.firstOrNull() ?: "") +
                            "\n\nSe ejecuta en:\n" + (m["match"].orEmpty() + m["include"].orEmpty()).joinToString("\n"))
                        .setPositiveButton("Instalar") { _, _ ->
                            prepare(code) { say(if (store.install(code)) "Script actualizado" else "Script instalado") }
                        }.setNegativeButton("Cancelar", null).show()
                }
            } catch (e: Exception) { runOnUiThread { say("Error: ${e.message}") } }
        }
    }
}

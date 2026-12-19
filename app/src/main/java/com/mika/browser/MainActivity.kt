package com.mika.browser

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.content.Context
import android.app.ActivityManager
import android.content.ComponentCallbacks2
import org.json.JSONArray
import org.json.JSONObject
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import org.mozilla.geckoview.*

class MainActivity : Activity() {
    companion object { private var sharedRuntime: GeckoRuntime? = null }
    private val prefs by lazy { getSharedPreferences("mika", MODE_PRIVATE) }
    private val runtime by lazy { sharedRuntime ?: GeckoRuntime.create(applicationContext, PrivacyPolicy.runtimeSettings()).also { sharedRuntime = it } }
    // Rust owns tab metadata, selection, LRU, history, favorites and settings.
    // Kotlin owns only the Android view and currently open Gecko handles.
    private val sessions = mutableMapOf<Int, GeckoSession>()
    private var attachedId: Int? = null
    private val snapshot get() = NativeCore.obj("snapshot")
    private val active get() = (NativeCore.call("active") as Number).toInt()
    private fun activeSession() = sessions[active]
    private fun tab(id: Int = active): JSONObject? = NativeCore.call("tab","id" to id) as? JSONObject
    private fun persist() { prefs.edit().putString("rustState",NativeCore.obj("stored").toString()).apply() }
    private fun setting(key: String, default: String): String = NativeCore.call("get","key" to key) as? String ?: default
    private fun setting(key: String, default: Int): Int = (NativeCore.call("get","key" to key) as? Number)?.toInt() ?: default
    private fun setting(key: String, default: Boolean): Boolean = NativeCore.call("get","key" to key) as? Boolean ?: default
    private fun save(key: String, value: Any) { NativeCore.obj("set","key" to key,"value" to value); persist() }
    private val defaultMode get(): String {
        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return if(am.isLowRamDevice || info.totalMem < 3500L * 1024 * 1024) "Léger" else "Équilibré"
    }
    private val memoryMode get() = setting("memory",defaultMode)
    private val sessionCap get() = when(memoryMode) { "Léger" -> 1; "Confort" -> 5; else -> 3 }
    private var attached = false
    private var extension: WebExtension? = null
    private var privateBlocker = false
    private var blockerStatus = "Initialisation…"
    private lateinit var root: LinearLayout
    private lateinit var web: GeckoView
    private lateinit var address: EditText
    private lateinit var counter: TextView
    private lateinit var status: TextView
    private lateinit var backButton: TextView
    private lateinit var forwardButton: TextView
    private val theme get() = setting("theme", "AMOLED")
    private val glass get() = theme == "Liquid Glass"
    private val light get() = theme == "Clair"
    private val accent get() = setting("accent", 0xFFB5A2FF.toInt())
    private val fg get() = if (light) 0xFF202127.toInt() else Color.WHITE
    private val bg get() = if (light) 0xFFF4F3F8.toInt() else if (theme == "Sombre") 0xFF1B1C23.toInt() else 0xFF08090D.toInt()
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun alpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)
    private fun surface(radius: Int = 24): GradientDrawable {
        val opacity = setting("glassOpacity", 60) * 255 / 100
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, if (glass) intArrayOf(alpha(Color.WHITE, (opacity * .55).toInt()), alpha(accent, (opacity * .22).toInt()), alpha(Color.WHITE, (opacity * .12).toInt())) else intArrayOf(if (light) Color.WHITE else 0xFF23242C.toInt(), if (light) Color.WHITE else 0xFF23242C.toInt())).apply {
            cornerRadius = dp(radius).toFloat(); setStroke(dp(1), if (glass) alpha(Color.WHITE, 76) else alpha(fg, 18))
        }
    }
    private fun text(s: String, size: Float = 16f) = TextView(this).apply { text = s; textSize = size; setTextColor(fg); gravity = Gravity.CENTER_VERTICAL }
    private fun button(s: String, desc: String, action: () -> Unit) = text(s, 20f).apply {
        gravity = Gravity.CENTER; contentDescription = desc; minWidth = dp(44); minHeight = dp(44); background = surface(18); setOnClickListener { action() }; isFocusable = true
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NativeCore.obj("init","stored" to (prefs.getString("rustState", "") ?: ""))
        persist() // Apply history opt-out on disk as well.
        buildUi()
        initBlocker()
    }
    private fun buildUi() {
        detach()
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(8));
            background = if (glass) GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF10141E.toInt(), alpha(accent, 255).let { Color.rgb(Color.red(it)/5,Color.green(it)/5,Color.blue(it)/4) }, 0xFF090A11.toInt())) else GradientDrawable().apply { setColor(bg) }
            fitsSystemWindows = true; isFocusableInTouchMode = true
        }
        window.statusBarColor = bg; window.navigationBarColor = bg
        window.decorView.systemUiVisibility = if (light) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8),0,dp(8),dp(4)) }
        header.addView(text("mika.", 25f).apply { setTextColor(if (light) fg else accent); setTypeface(null, android.graphics.Typeface.BOLD) }, LinearLayout.LayoutParams(0, dp(42), 1f))
        status = text(blockerStatus, 11f).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL; maxLines = 1; contentDescription = "État uBlock Origin" }
        header.addView(status, LinearLayout.LayoutParams(dp(145), dp(42)))
        root.addView(header)
        web = GeckoView(this)
        val page = FrameLayout(this).apply { background = surface(20); clipToOutline = true; addView(web, FrameLayout.LayoutParams(-1,-1)) }
        val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = surface(26); setPadding(dp(8),dp(8),dp(8),dp(6)) }
        address = EditText(this).apply {
            setSingleLine(true); textSize = 15f; setTextColor(fg); setHintTextColor(alpha(fg,145)); hint = "Rechercher ou saisir une URL"; setPadding(dp(16),0,dp(12),0); background = surface(20); inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI; imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING; importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO; setSelectAllOnFocus(true)
            setOnEditorActionListener { _, action, event -> if (action == EditorInfo.IME_ACTION_GO || (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)) { navigate(text.toString()); true } else false }
        }
        address.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) updateAddress() }
        controls.addView(address, LinearLayout.LayoutParams(-1,dp(48)))
        val nav = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0,dp(6),0,0) }
        fun add(v: View) { nav.addView(v, LinearLayout.LayoutParams(0,dp(44),1f).apply { setMargins(dp(2),0,dp(2),0) }) }
        backButton = button("‹", "Retour") { if(tab()?.optBoolean("back") == true) activeSession()?.goBack() }; add(backButton)
        forwardButton = button("›", "Suivant") { if(tab()?.optBoolean("forward") == true) activeSession()?.goForward() }; add(forwardButton)
        add(button("↻", "Actualiser") { activeSession()?.reload() })
        counter = button("1", "Onglets") { showTabs() }; add(counter)
        add(button("+", "Nouvel onglet") { newTab(false) })
        add(button("⋯", "Menu") { showMenu() })
        controls.addView(nav)
        if (setting("bottom",true)) { root.addView(page, LinearLayout.LayoutParams(-1,0,1f)); root.addView(controls, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(8) }) }
        else { root.addView(controls, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(8) }); root.addView(page, LinearLayout.LayoutParams(-1,0,1f)) }
        setContentView(root)
        attach(active)
    }
    private fun detach() {
        if (attached) { web.releaseSession(); attached = false }
        attachedId = null
    }
    private fun newTab(privateMode: Boolean) {
        val result = NativeCore.obj("new","private" to privateMode)
        if(result.has("error")) { Toast.makeText(this,result.getString("error"),Toast.LENGTH_SHORT).show(); return }
        attach(active)
    }
    private fun openSession(id: Int): GeckoSession {
        val t = requireNotNull(tab(id))
        val session = GeckoSession(GeckoSessionSettings.Builder().usePrivateMode(t.getBoolean("private")).useTrackingProtection(true).build())
        sessions[id] = session
        session.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onAndroidPermissionsRequest(session: GeckoSession, permissions: Array<out String>?, callback: GeckoSession.PermissionDelegate.Callback) { callback.reject() }
            override fun onMediaPermissionRequest(session: GeckoSession, uri: String, video: Array<out GeckoSession.PermissionDelegate.MediaSource>?, audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?, callback: GeckoSession.PermissionDelegate.MediaCallback) { callback.reject() }
            override fun onContentPermissionRequest(session: GeckoSession, perm: GeckoSession.PermissionDelegate.ContentPermission): GeckoResult<Int> =
                GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
        }
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
                val allowed = NativeCore.call("allowNavigation", "url" to request.uri) == true
                return GeckoResult.fromValue(if (allowed) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
            }
            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                if(sessions[id] !== session) return
                NativeCore.obj("nav","id" to id,"back" to canGoBack); if(id == active) updateNav()
            }
            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                if(sessions[id] !== session) return
                NativeCore.obj("nav","id" to id,"forward" to canGoForward); if(id == active) updateNav()
            }
            override fun onLocationChange(session: GeckoSession, url: String?, perms: List<GeckoSession.PermissionDelegate.ContentPermission>, hasUserGesture: Boolean) {
                if(sessions[id] !== session) return
                // Show the actual committed location, including blank pages.
                if(url.isNullOrBlank()) return
                NativeCore.obj("location","id" to id,"url" to url)
                if(!t.getBoolean("private") && setting("saveHistory",false)) persist()
                if(id == active && !address.hasFocus()) updateAddress()
            }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                if(sessions[id] === session) NativeCore.obj("title","id" to id,"title" to (title ?: "Nouvel onglet"))
            }
        }
        session.open(runtime)
        return session
    }
    private fun unload(id: Int) {
        if(attachedId == id) detach()
        sessions.remove(id)?.let { it.setActive(false); it.close() }
        NativeCore.obj("nav","id" to id,"back" to false,"forward" to false)
    }
    private fun enforceLimit(cap: Int = sessionCap) {
        val victims = NativeCore.array("evict","live" to JSONArray(sessions.keys.toList()),"cap" to cap)
        for(i in 0 until victims.length()) unload(victims.getInt(i))
    }
    private fun attach(id: Int) {
        if(tab(id) == null) return
        detach()
        NativeCore.obj("select","id" to id)
        sessions.forEach { (key, session) -> if(key != id) { session.setActive(false); runtime.webExtensionController.setTabActive(session,false) } }
        // Close cold sessions BEFORE opening the next one, to cap peak live pages.
        enforceLimit()
        val savedUrl = requireNotNull(tab(id)).getString("url")
        val fresh = !sessions.containsKey(id)
        val session = sessions[id] ?: openSession(id)
        web.setSession(session); attached = true; attachedId = id
        session.setActive(true); runtime.webExtensionController.setTabActive(session,true)
        if(fresh) session.loadUri(if (NativeCore.call("allowNavigation", "url" to savedUrl) == true) savedUrl else "about:blank")
        updateAddress(); updateNav(); root.requestFocus()
    }
    private fun updateAddress() { val t = tab() ?: return; val url = t.getString("url"); address.setText(if(url == "about:blank") "" else url); window.setFlags(if(t.getBoolean("private")) WindowManager.LayoutParams.FLAG_SECURE else 0, WindowManager.LayoutParams.FLAG_SECURE); address.hint = if(t.getBoolean("private")) "Navigation privée" else "Rechercher ou saisir une URL" }
    private fun updateNav() { val t = tab() ?: return; backButton.alpha = if(t.getBoolean("back")) 1f else .4f; forwardButton.alpha = if(t.getBoolean("forward")) 1f else .4f; counter.text = NativeCore.call("count").toString() }
    private fun navigate(input: String) { val session = activeSession() ?: return; val url = NativeCore.resolve(input,setting("engine","DuckDuckGo")); root.requestFocus(); (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(address.windowToken,0); if(url == "about:blank") { NativeCore.obj("location","id" to active,"url" to url); updateAddress() }; if (NativeCore.call("allowNavigation", "url" to url) == true) session.loadUri(url) else Toast.makeText(this,"Adresse non autorisée",Toast.LENGTH_SHORT).show() }
    private fun closeTab(id: Int) { unload(id); NativeCore.obj("close","id" to id); attach(active) }
    private fun showTabs() {
        val state = snapshot; val array = state.getJSONArray("tabs"); val items = (0 until array.length()).map { array.getJSONObject(it) }
        val labels = items.map { (if(it.getBoolean("private")) "Privé · " else "") + (if(sessions.containsKey(it.getInt("id"))) "" else "En veille · ") + it.getString("title") + "\n" + it.getString("url") }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Onglets · ${items.size}").setSingleChoiceItems(labels, items.indexOfFirst { it.getInt("id") == active }) { d,i -> attach(items[i].getInt("id")); d.dismiss() }.setPositiveButton("Nouvel onglet") { _,_ -> newTab(false) }.setNeutralButton("Privé") { _,_ -> newTab(true) }.setNegativeButton("Fermer l’actuel") { _,_ -> closeTab(active) }.show()
    }
    private fun showMenu() {
        AlertDialog.Builder(this).setTitle("Mika").setItems(arrayOf("Apparence", "Moteur de recherche", "uBlock Origin · $blockerStatus", "Ajouter aux favoris", "Favoris", "Historique", "Effacer l’historique", "Mémoire · $memoryMode", "Confidentialité et sécurité")) { _,i -> when(i) {
            0 -> appearance(); 1 -> chooseEngine(); 2 -> blockerMenu(); 3 -> favorite(); 4 -> showUrls("favorites", "Favoris"); 5 -> showUrls("history","Historique"); 6 -> { NativeCore.obj("clearHistory"); persist() }; 7 -> memoryMenu(); 8 -> privacyMenu()
        } }.show()
    }
    private fun privacyMenu() {
        val history = setting("saveHistory",false)
        AlertDialog.Builder(this).setTitle("Confidentialité et sécurité")
            .setItems(arrayOf("Historique local : ${if(history) "activé" else "désactivé"}", "Effacer cookies, cache et onglets", "Politique de confidentialité")) { _, i -> when(i) {
                0 -> AlertDialog.Builder(this).setTitle("Historique local").setMessage("Désactiver efface aussi l’historique Mika existant. Les cookies des sites sont gérés séparément.").setPositiveButton("Activer") { _,_ -> save("saveHistory",true) }.setNegativeButton("Désactiver et effacer") { _,_ -> save("saveHistory",false) }.setNeutralButton("Annuler",null).show()
                1 -> AlertDialog.Builder(this).setTitle("Effacer les données de navigation ?").setMessage("Ferme tous les onglets, efface l’historique, les cookies, le cache et les données des sites. Les favoris restent. Tu seras déconnecté des sites.").setPositiveButton("Effacer") { _,_ -> clearBrowsingData() }.setNegativeButton("Annuler",null).show()
                2 -> AlertDialog.Builder(this).setTitle("Mika et tes données").setMessage("Aucun compte, serveur de collecte, SDK publicitaire ou analytique Mika. GPC activé. Historique facultatif, local. Les sites, moteurs de recherche, fournisseurs DNS et services de protection peuvent recevoir des données nécessaires à leur fonctionnement. GPC ne garantit pas leur respect. Aucun anonymat garanti.").setPositiveButton("Fermer",null).show()
            } }.setNegativeButton("Fermer",null).show()
    }
    private fun clearBrowsingData() {
        val dialog = AlertDialog.Builder(this).setTitle("Effacement en cours").setMessage("Fermeture des sessions et nettoyage des données Gecko.").setCancelable(false).create()
        dialog.show()
        detach(); sessions.keys.toList().forEach { unload(it) }
        NativeCore.obj("resetBrowsing"); persist()
        runtime.storageController.clearData(StorageController.ClearFlags.ALL).accept({ _ ->
            runOnUiThread { if (!isFinishing && !isDestroyed) { dialog.dismiss(); attach(active); initBlocker(); Toast.makeText(this,"Données de navigation effacées",Toast.LENGTH_SHORT).show() } }
        }, { _ -> runOnUiThread { if (!isFinishing && !isDestroyed) { dialog.dismiss(); attach(active); Toast.makeText(this,"Effacement Gecko non confirmé",Toast.LENGTH_LONG).show() } } })
    }
    private fun memoryMenu() {
        val modes = arrayOf("Léger","Équilibré","Confort")
        val labels = arrayOf("Léger · 1 session", "Équilibré · 3 sessions", "Confort · 5 sessions")
        AlertDialog.Builder(this).setTitle("Mémoire · ${sessions.size} session(s) ouverte(s)").setSingleChoiceItems(labels,modes.indexOf(memoryMode)) { d,i -> save("memory",modes[i]); enforceLimit(); d.dismiss() }.setNegativeButton("Fermer",null).show()
    }
    override fun onTrimMemory(level: Int) { super.onTrimMemory(level); if(sessions.isNotEmpty() && level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) enforceLimit(1) }
    override fun onLowMemory() { super.onLowMemory(); if(sessions.isNotEmpty()) enforceLimit(1) }
    private fun appearance() {
        AlertDialog.Builder(this).setTitle("Apparence").setItems(arrayOf("Thème : $theme", "Couleur d’accent", "Intensité du verre", "Position de la barre d’adresse")) { _,i -> when(i) {
            0 -> { val themes = arrayOf("AMOLED","Sombre","Clair","Liquid Glass"); AlertDialog.Builder(this).setTitle("Thème").setSingleChoiceItems(themes, themes.indexOf(theme)) { d,n -> save("theme",themes[n]); d.dismiss(); buildUi() }.show() }
            1 -> { val input = EditText(this).apply { setSingleLine(true); setText(String.format("#%06X", accent and 0xFFFFFF)); hint = "#B5A2FF" }; AlertDialog.Builder(this).setTitle("Couleur HEX").setView(input).setPositiveButton("Appliquer") { _,_ -> try { require(input.text.toString().matches(Regex("#[0-9a-fA-F]{6}"))); save("accent",Color.parseColor(input.text.toString())); buildUi() } catch(e: IllegalArgumentException) { Toast.makeText(this,"Couleur invalide",Toast.LENGTH_SHORT).show() } }.setNegativeButton("Annuler",null).show() }
            2 -> { val seek = SeekBar(this).apply { max = 70; progress = setting("glassOpacity",60)-25 }; AlertDialog.Builder(this).setTitle("Intensité Liquid Glass").setView(seek).setPositiveButton("Appliquer") { _,_ -> save("glassOpacity",seek.progress+25); buildUi() }.setNegativeButton("Annuler",null).show() }
            3 -> AlertDialog.Builder(this).setTitle("Barre d’adresse").setItems(arrayOf("En haut","En bas")) { _,n -> save("bottom",n==1); buildUi() }.show()
        } }.show()
    }
    private fun chooseEngine() { val engines = arrayOf("DuckDuckGo","Google","Brave"); AlertDialog.Builder(this).setTitle("Recherche").setSingleChoiceItems(engines, engines.indexOf(setting("engine","DuckDuckGo"))) { d,n -> save("engine",engines[n]); d.dismiss() }.show() }
    private fun blockerState(s: String) { blockerStatus = s; if(::status.isInitialized) status.text = s }
    private fun initBlocker() {
        runtime.webExtensionController.ensureBuiltIn("resource://android/assets/ublock/", "uBlock0@raymondhill.net").accept({ ext ->
            runOnUiThread { if(ext != null) {
                runtime.webExtensionController.setAllowedInPrivateBrowsing(ext,true).accept({ updated ->
                    runOnUiThread { if(updated != null) { extension = updated; privateBlocker = updated.metaData?.allowedInPrivateBrowsing == true; applyBlocker(setting("blocker",true)) } else blockerState("uBO · privé non confirmé") }
                }, { _ -> runOnUiThread { extension = ext; privateBlocker = false; applyBlocker(setting("blocker",true)) } })
            } else blockerState("uBO indisponible") }
        }, { _ -> runOnUiThread { blockerState("uBO indisponible") } })
    }
    private fun applyBlocker(enabled: Boolean) {
        val ext = extension ?: return; blockerState("uBO · réglage…")
        val c = runtime.webExtensionController
        val operation = if(enabled) c.enable(ext, WebExtensionController.EnableSource.USER) else c.disable(ext, WebExtensionController.EnableSource.USER)
        operation.accept({ next -> runOnUiThread { if(next != null) { extension = next; save("blocker",enabled); blockerState(if(enabled) if(privateBlocker) "uBO · activé" else "uBO · privé non confirmé" else "uBO · désactivé") } else blockerState("uBO · erreur") } }, { _ -> runOnUiThread { blockerState("uBO · erreur") } })
    }
    private fun blockerMenu() { AlertDialog.Builder(this).setTitle("uBlock Origin").setMessage("$blockerStatus. Autorisation en navigation privée : ${if(privateBlocker) "accordée" else "non confirmée"}. Le filtrage réel doit être testé.").setPositiveButton("Activer") { _,_ -> applyBlocker(true) }.setNegativeButton("Désactiver") { _,_ -> applyBlocker(false) }.setNeutralButton("Fermer",null).show() }
    private fun favorite() { val t = tab() ?: return; if(t.getBoolean("private") || !t.getString("url").startsWith("http")) return; NativeCore.obj("favorite"); persist(); Toast.makeText(this,"Favori ajouté",Toast.LENGTH_SHORT).show() }
    private fun showUrls(key: String, title: String) { val a = NativeCore.array("urls","key" to key); val items = (0 until a.length()).map { a.getString(it) }; AlertDialog.Builder(this).setTitle(title).setItems(items.toTypedArray()) { _,i -> navigate(items[i]) }.setNegativeButton("Fermer",null).show() }
    @Deprecated("Legacy system back callback") override fun onBackPressed() { if(tab()?.optBoolean("back") == true) activeSession()?.goBack() else super.onBackPressed() }
    override fun onDestroy() { detach(); val open = sessions.values.toList(); sessions.clear(); open.forEach { it.close() }; super.onDestroy() }
}

package com.mika.browser

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.RectF
import android.graphics.Typeface
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.Drawable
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
    private lateinit var home: ScrollView
    private lateinit var orb: OrbitView
    private lateinit var homeTitle: TextView
    private lateinit var homeSubtitle: TextView
    private lateinit var homeActions: LinearLayout
    private var homePrivate: Boolean? = null
    private val motion get() = prefs.getBoolean("motion", true) && memoryMode != "Léger" && ValueAnimator.areAnimatorsEnabled()
    private lateinit var web: GeckoView
    private lateinit var address: EditText
    private lateinit var counter: TextView
    private lateinit var status: TextView
    private lateinit var backButton: TextView
    private lateinit var forwardButton: TextView
    private val theme get() = setting("theme", "Aurora")
    private val aurora get() = theme == "Aurora"
    private val glass get() = theme == "Liquid Glass"
    private val light get() = theme == "Clair"
    private val accent get() = setting("accent", 0xFFB5A2FF.toInt())
    private val fg get() = if (light) 0xFF202127.toInt() else Color.WHITE
    private val bg get() = if (light) 0xFFF4F3F8.toInt() else if (theme == "Sombre") 0xFF1B1C23.toInt() else if(aurora) 0xFF090B12.toInt() else Color.BLACK
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun alpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)
    private fun surface(radius: Int = 24): GradientDrawable {
        val opacity = setting("glassOpacity", 60) * 255 / 100
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, if (glass) intArrayOf(alpha(Color.WHITE, (opacity * .55).toInt()), alpha(accent, (opacity * .22).toInt()), alpha(Color.WHITE, (opacity * .12).toInt())) else intArrayOf(if (light) Color.WHITE else 0xFF23242C.toInt(), if (light) Color.WHITE else 0xFF23242C.toInt())).apply {
            cornerRadius = dp(radius).toFloat(); setStroke(dp(1), if (glass) alpha(Color.WHITE, 76) else alpha(fg, 18))
        }
    }
    private fun tintSurface(radius: Int, color: Int, stroke: Int = alpha(fg, 24)) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat(); setColor(color); setStroke(dp(1), stroke)
    }
    private fun ripple(content: Drawable, radius: Int): RippleDrawable = RippleDrawable(
        ColorStateList.valueOf(alpha(accent, 45)), content, tintSurface(radius, Color.WHITE, Color.TRANSPARENT))
    private fun text(s: String, size: Float = 16f) = TextView(this).apply { text = s; textSize = size; setTextColor(fg); gravity = Gravity.CENTER_VERTICAL }
    private fun button(s: String, desc: String, action: () -> Unit) = text(s, 20f).apply {
        gravity = Gravity.CENTER; contentDescription = desc; minWidth = dp(44); minHeight = dp(44); background = ripple(tintSurface(16, alpha(fg, if (light) 9 else 12), alpha(fg, 12)), 16); setOnClickListener { action() }; isFocusable = true
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NativeCore.obj("init","stored" to (prefs.getString("rustState", "") ?: ""))
        persist() // Apply history opt-out on disk as well.
        buildUi()
        initBlocker()
    }
    private fun buildUi() {
        if (::orb.isInitialized) orb.stopMotion()
        detach()
        homePrivate = null
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(4), dp(12), dp(10));
            background = if (glass) GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF10141E.toInt(), alpha(accent, 255).let { Color.rgb(Color.red(it)/5,Color.green(it)/5,Color.blue(it)/4) }, 0xFF090A11.toInt())) else GradientDrawable().apply { setColor(bg) }
            fitsSystemWindows = true; isFocusableInTouchMode = true
        }
        window.statusBarColor = bg; window.navigationBarColor = bg
        window.decorView.systemUiVisibility = if (light) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8),0,dp(2),dp(8)) }
        header.addView(text("mika.", 25f).apply {
            setTextColor(fg); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); letterSpacing = -.06f
            contentDescription = "Accueil Mika"; isFocusable = true; setOnClickListener { navigate("") }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        status = text(blockerStatus, 11f).apply {
            gravity = Gravity.CENTER; maxLines = 1; contentDescription = "État uBlock Origin"
            setPadding(dp(10),0,dp(10),0); background = ripple(tintSurface(20, alpha(accent, 20), alpha(accent, 60)),20)
            isFocusable = true; setOnClickListener { blockerMenu() }
        }
        header.addView(status, LinearLayout.LayoutParams(dp(150), dp(36)))
        root.addView(header)
        web = GeckoView(this)
        home = createHome()
        val page = FrameLayout(this).apply {
            background = surface(22); clipToOutline = true
            addView(web, FrameLayout.LayoutParams(-1,-1))
            addView(home, FrameLayout.LayoutParams(-1,-1))
        }
        val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = surface(26); setPadding(dp(8),dp(8),dp(8),dp(6)) }
        address = EditText(this).apply {
            setSingleLine(true); textSize = 15f; setTextColor(fg); setHintTextColor(alpha(fg,145)); hint = "Rechercher ou saisir une URL"; setPadding(dp(16),0,dp(12),0); background = tintSurface(20, alpha(fg, if (light) 9 else 14), alpha(accent, 60)); inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI; imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING; importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO; setSelectAllOnFocus(true)
            setOnEditorActionListener { _, action, event -> if (action == EditorInfo.IME_ACTION_GO || (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)) { navigate(text.toString()); true } else false }
        }
        address.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) updateAddress() }
        controls.addView(address, LinearLayout.LayoutParams(-1,dp(48)))
        val nav = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0,dp(6),0,0) }
        fun add(v: View) { nav.addView(v, LinearLayout.LayoutParams(0,dp(44),1f).apply { setMargins(dp(2),0,dp(2),0) }) }
        backButton = button("←", "Retour") { if(tab()?.optBoolean("back") == true) activeSession()?.goBack() }; add(backButton)
        forwardButton = button("→", "Suivant") { if(tab()?.optBoolean("forward") == true) activeSession()?.goForward() }; add(forwardButton)
        add(button("⟳", "Actualiser") { activeSession()?.reload() })
        counter = button("1", "Onglets") { showTabs() }; add(counter)
        add(button("+", "Nouvel onglet") { newTab(false) })
        add(button("⋯", "Menu") { showMenu() })
        controls.addView(nav)
        if (setting("bottom",true)) { root.addView(page, LinearLayout.LayoutParams(-1,0,1f)); root.addView(controls, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(8) }) }
        else { root.addView(controls, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(8) }); root.addView(page, LinearLayout.LayoutParams(-1,0,1f)) }
        setContentView(root)
        attach(active)
    }
    private fun createHome(): ScrollView {
        val scroller = ScrollView(this).apply {
            isFillViewport = true; isVerticalScrollBarEnabled = false
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, if(light)
                intArrayOf(0xFFF9F7FF.toInt(), 0xFFEFEAFB.toInt(), 0xFFF8F9FC.toInt())
                else intArrayOf(bg, if(glass) 0xFF24213C.toInt() else if(aurora) 0xFF24243D.toInt() else if(theme == "AMOLED") Color.BLACK else 0xFF151320.toInt(), bg))
            visibility = View.GONE
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL
            setPadding(dp(18),dp(22),dp(18),dp(22))
        }
        scroller.addView(body, FrameLayout.LayoutParams(-1,-2))
        fun append(v: View, h: Int = -2, top: Int = 0) {
            body.addView(v, LinearLayout.LayoutParams(-1, if(h < 0) h else dp(h)).apply { topMargin = dp(top) })
        }
        append(text("M I K A   /   A U R O R A", 11f).apply {
            gravity = Gravity.CENTER; letterSpacing = .12f; setTextColor(if(light) fg else accent)
        })
        orb = OrbitView(this, accent, light).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        append(orb, 184, 6)
        homeTitle = text("Internet, à toi.", 33f).apply {
            gravity = Gravity.CENTER; typeface = Typeface.create("sans-serif-medium",Typeface.NORMAL); letterSpacing = -.045f
        }
        append(homeTitle)
        homeSubtitle = text("Un espace calme pour explorer le web.", 14f).apply {
            gravity = Gravity.CENTER; setTextColor(alpha(fg, 170)); setPadding(0,0,0,dp(3))
        }
        append(homeSubtitle, -2, 8)
        val search = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16),0,dp(16),0)
            background = ripple(tintSurface(23, alpha(fg, if(light) 12 else 17), alpha(accent, 105)),23)
            isFocusable = true; contentDescription = "Rechercher sur le web"
            setOnClickListener {
                address.requestFocus()
                (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(address,InputMethodManager.SHOW_IMPLICIT)
            }
        }
        search.addView(text("⌕", 28f).apply { setTextColor(if(light) fg else accent) },LinearLayout.LayoutParams(dp(36),-1))
        search.addView(text("Explorer le web", 16f),LinearLayout.LayoutParams(0,-1,1f))
        search.addView(text("→", 21f).apply { gravity = Gravity.CENTER },LinearLayout.LayoutParams(dp(32),-1))
        append(search, 58, 24)
        homeActions = LinearLayout(this).apply { gravity = Gravity.CENTER; orientation = LinearLayout.HORIZONTAL }
        append(homeActions, 76, 12)
        append(text("Sans compte Mika · Historique facultatif", 11f).apply {
            gravity = Gravity.CENTER; setTextColor(alpha(fg,150))
        }, -2, 22)
        return scroller
    }
    private fun homeCard(symbol: String, label: String, action: () -> Unit) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = ripple(tintSurface(18,alpha(fg,if(light) 10 else 13),alpha(fg,22)),18)
            isFocusable = true; contentDescription = label; setOnClickListener { action() }
        }
        card.addView(text(symbol,24f).apply { gravity = Gravity.CENTER; setTextColor(if(light) fg else accent) })
        card.addView(text(label,12f).apply { gravity = Gravity.CENTER; setPadding(0,dp(4),0,0) })
        homeActions.addView(card,LinearLayout.LayoutParams(0,-1,1f).apply { setMargins(dp(3),0,dp(3),0) })
    }
    private fun showHome(show: Boolean, privateMode: Boolean = false) {
        if(!::home.isInitialized) return
        val entering = show && home.visibility != View.VISIBLE
        if(show && homePrivate != privateMode) {
            homePrivate = privateMode
            homeTitle.text = if(privateMode) "Espace privé." else "Internet, à toi."
            homeSubtitle.text = if(privateMode) "Les sites peuvent toujours voir ta connexion." else "Un espace calme pour explorer le web."
            homeActions.removeAllViews()
            if(privateMode) homeCard("＋","Normal") { newTab(false) }
            else {
                homeCard("☆","Favoris") { showUrls("favorites","Favoris") }
                homeCard("◈","Privé") { newTab(true) }
            }
            homeCard("✳","Thème") { appearance() }
        }
        home.visibility = if(show) View.VISIBLE else View.GONE
        web.visibility = if(show) View.INVISIBLE else View.VISIBLE
        if(entering && motion) orb.startMotion() else if(!show) orb.stopMotion()
    }
    // Native, bounded 3D-style animation; no web content, external textures,
    // network requests or endless animation loops. The static frame works in low-memory mode.
    private class OrbitView(context: Context, private val accentColor: Int, private val isLight: Boolean) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val oval = RectF()
        private var phase = 0f
        private var animation: ValueAnimator? = null
        private var sphere: RadialGradient? = null
        private var halo: RadialGradient? = null
        private var ring: LinearGradient? = null
        private var radius = 0f
        private fun a(c: Int, opacity: Int) = (c and 0xFFFFFF) or (opacity shl 24)
        override fun onSizeChanged(w: Int,h: Int,oldw: Int,oldh: Int) {
            radius = minOf(w,h) * .31f
            if(radius <= 0) return
            sphere = RadialGradient(-radius*.36f,-radius*.42f,radius*1.65f,
                intArrayOf(Color.WHITE,accentColor,0xFF3B3268.toInt(),0xFF171226.toInt()),
                floatArrayOf(0f,.26f,.68f,1f),Shader.TileMode.CLAMP)
            halo = RadialGradient(0f,0f,radius*1.75f,intArrayOf(a(accentColor,if(isLight) 65 else 95),a(accentColor,0)),null,Shader.TileMode.CLAMP)
            ring = LinearGradient(-radius*1.5f,0f,radius*1.5f,0f,
                intArrayOf(a(accentColor,45),if(isLight) 0xFF7461A9.toInt() else 0xFFEBE5FF.toInt(),a(accentColor,65)),null,Shader.TileMode.CLAMP)
        }
        fun startMotion() {
            stopMotion()
            animation = ValueAnimator.ofFloat(0f,1f).apply {
                duration = 2400; interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener { phase = it.animatedValue as Float; invalidate() }; start()
            }
        }
        fun stopMotion() { animation?.cancel(); animation = null }
        override fun onDetachedFromWindow() { stopMotion(); super.onDetachedFromWindow() }
        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            if(radius <= 0) return
            val r = radius
            c.save(); c.translate(width/2f,height/2f)
            paint.style = Paint.Style.FILL; paint.shader = halo; c.drawCircle(0f,0f,r*1.75f,paint)
            paint.shader = sphere; c.drawCircle(0f,0f,r,paint)
            paint.shader = null; paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.2f*resources.displayMetrics.density
            paint.color = a(Color.WHITE,125); c.drawCircle(0f,0f,r,paint)
            for(i in 0..2) {
                c.save(); c.rotate(-38f+i*57f+phase*24f)
                oval.set(-r*1.55f,-r*(.31f+i*.06f),r*1.55f,r*(.31f+i*.06f))
                paint.shader = ring; c.drawOval(oval,paint); c.restore()
            }
            paint.shader = null; paint.style = Paint.Style.FILL; paint.color = a(Color.WHITE,220)
            c.drawCircle(r*1.18f,-r*.92f,r*.045f,paint)
            c.restore()
        }
    }
    override fun onPause() { if(::orb.isInitialized) orb.stopMotion(); super.onPause() }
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
                if(id == active) {
                    showHome(url == "about:blank", t.getBoolean("private"))
                    if(!address.hasFocus()) updateAddress()
                }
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
        showHome(savedUrl == "about:blank", requireNotNull(tab(id)).getBoolean("private"))
        updateAddress(); updateNav(); root.requestFocus()
    }
    private fun updateAddress() { val t = tab() ?: return; val url = t.getString("url"); address.setText(if(url == "about:blank") "" else url); window.setFlags(if(t.getBoolean("private")) WindowManager.LayoutParams.FLAG_SECURE else 0, WindowManager.LayoutParams.FLAG_SECURE); address.hint = if(t.getBoolean("private")) "Navigation privée" else "Rechercher ou saisir une URL" }
    private fun updateNav() { val t = tab() ?: return; backButton.alpha = if(t.getBoolean("back")) 1f else .4f; forwardButton.alpha = if(t.getBoolean("forward")) 1f else .4f; counter.text = NativeCore.call("count").toString() }
    private fun navigate(input: String) { val session = activeSession() ?: return; val url = NativeCore.resolve(input,setting("engine","DuckDuckGo")); root.requestFocus(); (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(address.windowToken,0); if (NativeCore.call("allowNavigation", "url" to url) == true) { if(url == "about:blank") { NativeCore.obj("location","id" to active,"url" to url); updateAddress() }; showHome(url == "about:blank", tab()?.optBoolean("private") == true); session.loadUri(url) } else Toast.makeText(this,"Adresse non autorisée",Toast.LENGTH_SHORT).show() }
    private fun closeTab(id: Int) { unload(id); NativeCore.obj("close","id" to id); attach(active) }
    private fun reopenTab() {
        val result = NativeCore.obj("reopen")
        if(result.has("error")) Toast.makeText(this,result.getString("error"),Toast.LENGTH_SHORT).show()
        else attach(active)
    }
    private fun closePrivateTabs() {
        val items = snapshot.getJSONArray("tabs")
        val ids = (0 until items.length()).map { items.getJSONObject(it) }.filter { it.getBoolean("private") }.map { it.getInt("id") }
        ids.forEach { unload(it); NativeCore.obj("close","id" to it) }
        attach(active)
    }
    private fun sharePage() {
        val current = tab() ?: return
        if(current.optBoolean("private")) return
        val url = current.optString("url")
        if(!url.startsWith("https://") || NativeCore.call("allowNavigation","url" to url) != true) return
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(android.content.Intent.EXTRA_TEXT,url)
        }
        startActivity(android.content.Intent.createChooser(intent,"Partager le lien"))
    }
    private fun copyPage() {
        val current = tab() ?: return
        if(current.optBoolean("private")) return
        val url = current.optString("url")
        if(!url.startsWith("https://") || NativeCore.call("allowNavigation","url" to url) != true) return
        val clip = android.content.ClipData.newPlainText("Mika",url)
        (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(clip)
        Toast.makeText(this,"Lien copié",Toast.LENGTH_SHORT).show()
    }
    private fun panel(title: String, subtitle: String, populate: (LinearLayout, android.app.Dialog) -> Unit) {
        val dialog = android.app.Dialog(this)
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18),dp(12),dp(18),dp(18))
            background = tintSurface(30,if(light) 0xFFF9F7FC.toInt() else 0xFF191923.toInt(),alpha(accent,65))
        }
        val handle = View(this).apply { background = tintSurface(4,alpha(fg,95),Color.TRANSPARENT) }
        shell.addView(handle,LinearLayout.LayoutParams(dp(34),dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(16) })
        val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        heading.addView(text(title,26f).apply { typeface = Typeface.create("sans-serif-medium",Typeface.NORMAL); letterSpacing = -.035f },LinearLayout.LayoutParams(0,dp(46),1f))
        heading.addView(button("×","Fermer") { dialog.dismiss() },LinearLayout.LayoutParams(dp(44),dp(44)))
        shell.addView(heading)
        shell.addView(text(subtitle,13f).apply { setTextColor(alpha(fg,165)); setPadding(0,0,0,dp(14)) })
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        populate(content,dialog)
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(content,FrameLayout.LayoutParams(-1,-2)) }
        val height = minOf(dp(420), (resources.displayMetrics.heightPixels*.48f).toInt())
        shell.addView(scroll,LinearLayout.LayoutParams(-1,height))
        dialog.setContentView(shell)
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        // Dialogs have their own window: keep private-tab content out of screenshots.
        if(tab()?.optBoolean("private") == true) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.window?.setLayout((resources.displayMetrics.widthPixels-dp(20)).coerceAtLeast(dp(180)),-2)
        dialog.window?.setGravity(Gravity.BOTTOM)
    }
    private fun panelRow(parent: LinearLayout, symbol: String, title: String, detail: String = "", selected: Boolean = false, action: () -> Unit) {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12),dp(9),dp(12),dp(9))
            background = ripple(tintSurface(18,alpha(if(selected) accent else fg,if(selected) 35 else 9),alpha(if(selected) accent else fg,if(selected) 125 else 15)),18)
            isFocusable = true; contentDescription = if(detail.isEmpty()) title else "$title, $detail"; setOnClickListener { action() }
        }
        row.addView(text(symbol,23f).apply { gravity = Gravity.CENTER; setTextColor(if(light) fg else accent) },LinearLayout.LayoutParams(dp(40),dp(42)))
        val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8),0,dp(8),0) }
        labels.addView(text(title,15f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        if(detail.isNotEmpty()) labels.addView(text(detail,12f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(alpha(fg,155)) })
        row.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
        row.addView(text(if(selected) "●" else "›",16f).apply { gravity = Gravity.CENTER; setTextColor(if(selected) accent else alpha(fg,155)) },LinearLayout.LayoutParams(dp(20),dp(40)))
        parent.addView(row,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(7) })
    }
    private fun showTabs() {
        val array = snapshot.getJSONArray("tabs")
        val items = (0 until array.length()).map { array.getJSONObject(it) }
        val inPrivate = tab()?.optBoolean("private") == true
        panel("Tes espaces","${items.size} onglet(s) · ${sessions.size} session(s) active(s)") { content,dialog ->
            val filter = EditText(this).apply {
                setSingleLine(true); textSize = 15f; setTextColor(fg); setHintTextColor(alpha(fg,155))
                hint = "Rechercher un onglet"; setPadding(dp(16),0,dp(12),0)
                background = tintSurface(18,alpha(fg,12)); imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
            content.addView(filter,LinearLayout.LayoutParams(-1,dp(50)).apply { bottomMargin = dp(10) })
            panelRow(content,"＋","Nouvel onglet","Ouvrir un espace") { dialog.dismiss(); newTab(false) }
            panelRow(content,"◈","Navigation privée","Ouvrir un espace privé") { dialog.dismiss(); newTab(true) }
            if(!inPrivate && ((NativeCore.call("closedCount") as? Number)?.toInt() ?: 0) > 0) panelRow(content,"↶","Restaurer un onglet","Session actuelle uniquement") { dialog.dismiss(); reopenTab() }
            val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            content.addView(list)
            fun populate(query: String) {
                list.removeAllViews()
                for(item in items) {
                    val id = item.getInt("id")
                    val secret = item.getBoolean("private")
                    val hidden = secret && !inPrivate
                    val title = if(hidden) "Onglet privé" else item.optString("title","Nouvel onglet")
                    val detail = if(hidden) "Contenu masqué" else if(item.getString("url") == "about:blank") "Accueil Mika" else item.getString("url")
                    if(!title.contains(query,true) && !detail.contains(query,true)) continue
                    panelRow(list,if(secret) "◈" else "□",title,detail,id==active) { dialog.dismiss(); attach(id) }
                }
                if(list.childCount == 0) list.addView(text("Aucun résultat",14f).apply { setPadding(dp(12),dp(16),0,dp(16)) })
            }
            populate("")
            filter.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { populate(s?.toString()?.trim() ?: "") }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
            panelRow(content,"×","Fermer l’onglet actuel") { dialog.dismiss(); closeTab(active) }
            if(items.any { it.getBoolean("private") }) panelRow(content,"◇","Fermer tous les onglets privés") { dialog.dismiss(); closePrivateTabs() }
        }
    }
    private fun showMenu() {
        panel("Mika","Ton navigateur, tes réglages") { content,dialog ->
            fun item(icon: String,label: String,detail: String = "",action: () -> Unit) {
                panelRow(content,icon,label,detail) { dialog.dismiss(); action() }
            }
            item("✳","Apparence",theme) { appearance() }
            item("⌕","Moteur de recherche",setting("engine","DuckDuckGo")) { chooseEngine() }
            item("◈","uBlock Origin",blockerStatus) { blockerMenu() }
            item("＋","Ajouter aux favoris") { favorite() }
            item("☆","Favoris") { showUrls("favorites","Favoris") }
            if(tab()?.optBoolean("private") == false && tab()?.optString("url")?.startsWith("https://") == true) {
                item("↗","Partager le lien") { sharePage() }
                item("▣","Copier le lien") { copyPage() }
            }
            item("◷","Historique") { showUrls("history","Historique") }
            item("×","Effacer l’historique") { NativeCore.obj("clearHistory"); persist() }
            item("▤","Mémoire",memoryMode) { memoryMenu() }
            item("◇","Confidentialité et sécurité") { privacyMenu() }
        }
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
        AlertDialog.Builder(this).setTitle("Apparence").setItems(arrayOf("Thème : $theme", "Couleur d’accent", "Intensité du verre", "Position de la barre d’adresse", "Animations : ${if(prefs.getBoolean("motion",true)) "activées" else "désactivées"}")) { _,i -> when(i) {
            0 -> { val themes = arrayOf("Aurora","AMOLED","Sombre","Clair","Liquid Glass"); AlertDialog.Builder(this).setTitle("Thème").setSingleChoiceItems(themes, themes.indexOf(theme)) { d,n -> save("theme",themes[n]); d.dismiss(); buildUi() }.show() }
            1 -> { val input = EditText(this).apply { setSingleLine(true); setText(String.format("#%06X", accent and 0xFFFFFF)); hint = "#B5A2FF" }; AlertDialog.Builder(this).setTitle("Couleur HEX").setView(input).setPositiveButton("Appliquer") { _,_ -> try { require(input.text.toString().matches(Regex("#[0-9a-fA-F]{6}"))); save("accent",Color.parseColor(input.text.toString())); buildUi() } catch(e: IllegalArgumentException) { Toast.makeText(this,"Couleur invalide",Toast.LENGTH_SHORT).show() } }.setNegativeButton("Annuler",null).show() }
            2 -> { val seek = SeekBar(this).apply { max = 70; progress = setting("glassOpacity",60)-25 }; AlertDialog.Builder(this).setTitle("Intensité Liquid Glass").setView(seek).setPositiveButton("Appliquer") { _,_ -> save("glassOpacity",seek.progress+25); buildUi() }.setNegativeButton("Annuler",null).show() }
            3 -> AlertDialog.Builder(this).setTitle("Barre d’adresse").setItems(arrayOf("En haut","En bas")) { _,n -> save("bottom",n==1); buildUi() }.show()
            4 -> AlertDialog.Builder(this).setTitle("Animations").setMessage("Les animations sont aussi désactivées en mode mémoire léger et si Android les désactive.").setPositiveButton("Activer") { _,_ -> prefs.edit().putBoolean("motion",true).apply(); buildUi() }.setNegativeButton("Désactiver") { _,_ -> prefs.edit().putBoolean("motion",false).apply(); buildUi() }.show()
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
    private fun showUrls(key: String, title: String) {
        val a = NativeCore.array("urls","key" to key)
        val items = (0 until a.length()).map { a.getString(it) }
        panel(title,"${items.size} lien(s) · Stockage local") { content,dialog ->
            if(items.isEmpty()) content.addView(text("Aucun lien enregistré",15f).apply { setPadding(dp(12),dp(18),0,dp(18)) })
            val filter = EditText(this).apply {
                setSingleLine(true); textSize = 15f; setTextColor(fg); setHintTextColor(alpha(fg,155))
                hint = "Rechercher"; setPadding(dp(16),0,dp(12),0); background = tintSurface(18,alpha(fg,12))
                imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING; importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
            if(items.isNotEmpty()) content.addView(filter,LinearLayout.LayoutParams(-1,dp(50)).apply { bottomMargin = dp(10) })
            val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            content.addView(results)
            fun fill(query: String) {
                results.removeAllViews()
                for(url in items.filter { it.contains(query,true) }) {
                    val host = android.net.Uri.parse(url).host ?: url
                    panelRow(results,"↗",host,url) {
                        if(key != "favorites") { dialog.dismiss(); navigate(url) }
                        else AlertDialog.Builder(this).setTitle(host).setItems(arrayOf("Ouvrir","Supprimer le favori")) { _,which ->
                            dialog.dismiss()
                            if(which == 0) navigate(url)
                            else { NativeCore.obj("removeFavorite","url" to url); persist(); showUrls(key,title) }
                        }.setNegativeButton("Annuler",null).show()
                    }
                }
            }
            fill("")
            filter.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { fill(s?.toString()?.trim() ?: "") }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
    }
    @Deprecated("Legacy system back callback") override fun onBackPressed() { if(tab()?.optBoolean("back") == true) activeSession()?.goBack() else super.onBackPressed() }
    override fun onDestroy() { detach(); val open = sessions.values.toList(); sessions.clear(); open.forEach { it.close() }; super.onDestroy() }
}

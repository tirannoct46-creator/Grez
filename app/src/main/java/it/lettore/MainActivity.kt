package it.lettore

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

data class Item(val name: String, val group: String, val url: String, val series: String = "", val icon: String = "", val added: Long = 0)

private val RED = Color.rgb(106, 27, 154)
private val KINDS = listOf("live", "vod", "series")
private val TITLES = listOf("TV", "Film", "Serie")

class MainActivity : Activity() {
    private lateinit var player: ExoPlayer
    private lateinit var video: PlayerView
    private lateinit var stage: FrameLayout
    private lateinit var toolbar: LinearLayout
    private lateinit var catList: ListView
    private lateinit var catSearch: EditText
    private var heading = ""
    private lateinit var formatButton: Button
    private lateinit var home: ScrollView
    private lateinit var browse: LinearLayout
    private lateinit var panel: LinearLayout
    private lateinit var title: TextView
    private lateinit var search: EditText
    private lateinit var list: GridView
    private val adapter = ItemAdapter()
    private var all = listOf<Item>()
    private var shown = listOf<Item>()
    private var parent: List<Item>? = null
    private var playlist = listOf<Item>()
    private val cache = mutableMapOf<String, List<Item>>()
    private var group: String? = null
    private var playing: Item? = null
    private var full = false
    private var request = 0
    private val prefs by lazy { getSharedPreferences("p", MODE_PRIVATE) }
    private val isTv by lazy { packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) }

    private fun pref(key: String) = prefs.getString(key, "") ?: ""
    private fun save(key: String, value: String) = prefs.edit().putString(key, value).apply()
    private val source get() = pref("source").ifEmpty { if (pref("server").isNotEmpty()) "x" else "" }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        player = ExoPlayer.Builder(this).build()
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = say("Impossibile riprodurre il flusso")
        })
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        video = PlayerView(this).also { it.player = player; it.setBackgroundColor(Color.BLACK) }
        stage = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        stage.addView(video)
        formatButton = button("Formato", 12f) { chooseFormat() }.apply { visibility = View.GONE; alpha = 0.7f }
        stage.addView(formatButton, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        stage.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) stage.post { applyFormat() }
        }
        restartButton = button("⏮ Dall'inizio", 12f) { restart() }.apply { visibility = View.GONE; alpha = 0.8f }
        stage.addView(restartButton, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        buildHome()
        buildBrowse()
        val root = FrameLayout(this).apply { background = Stripes(); fitsSystemWindows = true }
        root.addView(home); root.addView(browse)
        buildLoading()
        root.addView(loading, FrameLayout.LayoutParams(dp(360), -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        setContentView(root)
        if (state == null) root.addView(Intro(this) { root.removeView(it) }, FrameLayout.LayoutParams(-1, -1))
        showHome()
        if (lists().isEmpty() && source.isNotEmpty()) storeList("Lista 1")
        reload()
        checkUpdate()
    }

    private fun shape(from: Int, to: Int, stroke: Int) =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(from, to)).apply {
            cornerRadius = dp(12).toFloat(); setStroke(dp(if (stroke == Color.WHITE) 4 else 1), stroke)
        }

    private fun button(label: String, size: Float, from: Int = 0xCC2B2B33.toInt(), to: Int = 0xCC0D0D10.toInt(),
                       action: () -> Unit) = Button(this).apply {
        text = label; textSize = size; isAllCaps = false; setTextColor(Color.WHITE)
        setPadding(dp(4), 0, dp(4), 0)
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(from, to, Color.WHITE))
            addState(intArrayOf(android.R.attr.state_pressed), shape(to, from, Color.WHITE))
            addState(intArrayOf(), shape(from, to, 0x55FFFFFF))
        }
        setOnClickListener { action() }
    }

    private fun row(height: Int, vararg views: View) = LinearLayout(this).apply {
        views.forEach { v ->
            addView(v, LinearLayout.LayoutParams(0, height, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
        }
    }

    private val tileBars = mutableListOf<ProgressBar>()
    private val tileInfo = mutableListOf<TextView>()
    private var refreshing = -1

    private fun tile(i: Int, label: String, from: Long, to: Long, height: Int): LinearLayout {
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(button(label, 24f, from.toInt(), to.toInt()) { section(i) },
            LinearLayout.LayoutParams(-1, dp(height)))
        val info = TextView(this).apply {
            textSize = 10f; setTextColor(Color.WHITE); maxLines = 2; setPadding(dp(8), 0, 0, 0)
        }
        val foot = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(0x99000000.toInt()) }
        foot.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
        foot.addView(button("⇄", 18f) { refreshSection(i) }.apply { contentDescription = "Aggiorna" },
            LinearLayout.LayoutParams(dp(48), dp(36)))
        column.addView(foot, LinearLayout.LayoutParams(-1, dp(38)))
        val small = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            visibility = View.INVISIBLE
            progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            indeterminateTintList = progressTintList
        }
        column.addView(small, LinearLayout.LayoutParams(-1, dp(6)))
        tileInfo.add(info); tileBars.add(small)
        return column
    }

    private fun buildHome() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val logo = ImageView(this).apply { setImageResource(R.drawable.logo); adjustViewBounds = true }
        top.addView(logo, LinearLayout.LayoutParams(dp(90), dp(56)))
        top.addView(TextClock(this).apply {
            format24Hour = "HH:mm  dd/MM/yyyy"; format12Hour = "HH:mm  dd/MM/yyyy"
            textSize = 13f; setTextColor(Color.WHITE); setPadding(dp(16), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(button("⚙", 24f) { settings() }.apply { contentDescription = "Impostazioni" },
            LinearLayout.LayoutParams(dp(56), dp(46)).apply { rightMargin = dp(8) })
        top.addView(button("", 1f) { playlists() }.apply {
            contentDescription = "Playlist"; foreground = SwitchUsers(); foregroundGravity = Gravity.FILL
        }, LinearLayout.LayoutParams(dp(56), dp(46)))
        box.addView(top)
        fun space(w: Int, weight: Float) = LinearLayout.LayoutParams(w, -2, weight).apply { setMargins(dp(6), dp(6), dp(6), 0) }
        val main = LinearLayout(this)
        main.addView(tile(0, "📺\nDIRETTA TV", 0xFF9333EA, 0xFF3B0764, 170), space(0, 1.1f))
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pair = LinearLayout(this)
        pair.addView(tile(1, "▶\nFILM", 0xFFDB2777, 0xFF4A0D2E, 110), space(0, 1f))
        pair.addView(tile(2, "🎬\nSERIE", 0xFF0891B2, 0xFF0B2545, 110), space(0, 1f))
        right.addView(pair)
        right.addView(row(dp(50), button("★ Preferiti", 13f) { favorites() },
            button("⏺ Registrazioni", 13f) { recordings() }, button("⏹ Ferma REC", 13f) { stopRecording() }))
        main.addView(right, LinearLayout.LayoutParams(0, -2, 2f))
        box.addView(main)
        box.addView(TextView(this).apply {
            text = "N'Bare iu a sviluppai: O Grez Porcellanato"; textSize = 11f
            setTextColor(Color.WHITE); gravity = Gravity.CENTER
        })
        home = ScrollView(this).apply { isFillViewport = true; addView(box) }
    }

    private fun updated(i: Int) { save("upd$i${pref("nome")}", System.currentTimeMillis().toString()); updateTimes() }

    private fun updateTimes() = tileInfo.forEachIndexed { i, view ->
        val last = pref("upd$i${pref("nome")}").toLongOrNull()
        val minutes = if (last == null) 0L else (System.currentTimeMillis() - last) / 60000
        view.text = "Ultimo aggiornamento: " + when {
            last == null -> "mai"
            minutes < 1 -> "adesso"
            minutes < 60 -> "$minutes min fa"
            minutes < 1440 -> "${minutes / 60} ore fa"
            else -> "${minutes / 1440} giorni fa"
        }
    }

    private fun endRefresh() {
        refreshing = -1
        tileBars.forEach { it.visibility = View.INVISIBLE }
    }

    private fun refreshSection(i: Int) {
        if (source.isEmpty()) { playlists(); return }
        when (source) {
            "x" -> load({ download(KINDS[i]) }) { cache[KINDS[i]] = it; updated(i) }
            "m3u" -> load({ parse(get(pref("url"))) }) { playlist = it; (0..2).forEach(::updated) }
            else -> load({ readFile(Uri.parse(pref("file"))) }) { playlist = it; (0..2).forEach(::updated) }
        }
        loading.visibility = View.GONE
        refreshing = i
        tileBars[i].isIndeterminate = true; tileBars[i].visibility = View.VISIBLE
    }

    private lateinit var loading: LinearLayout
    private lateinit var loadingText: TextView
    private lateinit var bar: ProgressBar

    private fun buildLoading() {
        loadingText = TextView(this).apply { setTextColor(Color.WHITE); gravity = Gravity.CENTER }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
        bar.indeterminateTintList = bar.progressTintList
        loading = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = shape(0xF0202026.toInt(), 0xF0000000.toInt(), Color.CYAN)
            addView(loadingText); addView(bar, LinearLayout.LayoutParams(-1, -2))
        }
    }

    // Percentuale se il server dichiara la dimensione, altrimenti i MB scaricati.
    private fun progress(done: Long, total: Long) = runOnUiThread {
        if (refreshing >= 0) {
            tileBars[refreshing].isIndeterminate = total <= 0
            if (total > 0) tileBars[refreshing].progress = (done * 100 / total).toInt()
        }
        bar.isIndeterminate = total <= 0
        if (total > 0) bar.progress = (done * 100 / total).toInt()
        val mb = String.format("%.1f MB", done / 1048576.0)
        loadingText.text = if (total > 0) "Download lista: ${bar.progress}%  ($mb)" else "Download lista: $mb"
    }

    private fun icon(label: String, action: () -> Unit) =
        button(label, 22f, Color.TRANSPARENT, Color.TRANSPARENT, action)

    private fun field(hintText: String, changed: () -> Unit) = EditText(this).apply {
        hint = hintText; setSingleLine(); textSize = 14f
        setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
        imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = changed()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }

    private fun buildBrowse() {
        catList = ListView(this)
        catList.selector = ColorDrawable(0x6622D3EE)
        catList.isDrawSelectorOnTop = true
        catList.setOnItemClickListener { _, _, i, _ ->
            group = groups[i].first; title.text = groups[i].second
            catList.invalidateViews(); render(); list.setSelection(0)
        }
        catSearch = field("🔍 Cerca nelle categorie") { fillCategories() }
        toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(0xEE000000.toInt())
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(icon("←") { onBackPressed() }, LinearLayout.LayoutParams(dp(52), dp(48)))
        head.addView(ImageView(this).apply { setImageResource(R.drawable.logo) },
            LinearLayout.LayoutParams(0, dp(46), 1f))
        head.addView(icon("✕") { showHome() }, LinearLayout.LayoutParams(dp(52), dp(48)))
        toolbar.addView(head)
        toolbar.addView(catSearch)
        toolbar.addView(catList, LinearLayout.LayoutParams(-1, 0, 1f))

        title = TextView(this).apply {
            textSize = 17f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; maxLines = 2
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        search = field("Cerca") { render() }.apply { visibility = View.GONE }
        list = GridView(this)
        list.selector = ColorDrawable(0x66FFFFFF)
        list.isDrawSelectorOnTop = true
        list.horizontalSpacing = dp(8); list.verticalSpacing = dp(8)
        list.setOnItemClickListener { _, _, i, _ -> open(shown[i]) }
        list.setOnItemLongClickListener { _, _, i, _ -> menu(shown[i]); true }
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        bar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(icon("🔍") {
            search.visibility = if (search.visibility == View.GONE) View.VISIBLE else View.GONE
            if (search.visibility == View.GONE) search.setText("") else search.requestFocus()
        }, LinearLayout.LayoutParams(dp(52), dp(48)))
        bar.addView(icon("⋮") {
            AlertDialog.Builder(this).setItems(arrayOf("Formato video", "Ferma registrazione")) { _, i ->
                if (i == 0) chooseFormat() else stopRecording()
            }.show()
        }, LinearLayout.LayoutParams(dp(44), dp(48)))
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xB0000000.toInt()); setPadding(dp(8), 0, dp(8), 0)
            addView(bar); addView(search)
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        browse = LinearLayout(this).apply {
            addView(toolbar, LinearLayout.LayoutParams(0, -1, 1f))
            addView(panel, LinearLayout.LayoutParams(0, -1, 2f))
            addView(stage, LinearLayout.LayoutParams(0, -1, 3f))
        }
    }

    private val formats = listOf("Originale", "16:9", "4:3", "21:9", "Esteso (riempi)", "Zoom (taglia i bordi)")

    private var favKeys = setOf<String>()
    private val poster get() = parent == null
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
    private val images = object : android.util.LruCache<String, android.graphics.Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount / 1024
    }

    // TV: canali con logo e anteprima. Film e Serie: griglia di locandine.
    private fun applyMode() {
        stage.visibility = if (full) View.VISIBLE else View.GONE
        list.numColumns = if (poster) 5 else 1
        list.adapter = adapter
    }

    private fun picture(view: ImageView, url: String) {
        view.tag = url
        view.setImageBitmap(images.get(url))
        if (!url.startsWith("http") || images.get(url) != null) return
        pool.execute {
            if (view.tag != url) return@execute
            runCatching {
                val c = URL(url).openConnection()
                c.connectTimeout = 8000; c.readTimeout = 8000
                val bytes = c.getInputStream().use { it.readBytes() }
                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                o.inSampleSize = maxOf(1, o.outWidth / 240)
                o.inJustDecodeBounds = false
                val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)!!
                images.put(url, bitmap)
                view.post { if (view.tag == url) view.setImageBitmap(bitmap) }
            }
        }
    }

    private inner class ItemAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parentView: android.view.ViewGroup): View {
            val tall = poster
            val cell = old as? FrameLayout ?: FrameLayout(this@MainActivity).apply {
                setBackgroundColor(0xFF16161A.toInt())
                val image = ImageView(context)
                val label = TextView(context).apply {
                    setTextColor(Color.WHITE); textSize = 11f; maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(dp(4), dp(3), dp(4), dp(3))
                }
                if (tall) {
                    label.gravity = Gravity.CENTER; label.setBackgroundColor(0xC0000000.toInt())
                    addView(image, FrameLayout.LayoutParams(-1, dp(150)))
                    addView(label, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
                } else {
                    addView(image, FrameLayout.LayoutParams(dp(56), dp(40), Gravity.CENTER_VERTICAL))
                    label.setPadding(dp(64), dp(10), dp(4), dp(10))
                    addView(label, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
                }
            }
            val item = shown[i]
            val image = cell.getChildAt(0) as ImageView
            image.scaleType = if (current == 1 || current == 2) ImageView.ScaleType.CENTER_CROP
                else ImageView.ScaleType.FIT_CENTER
            picture(image, item.icon)
            (cell.getChildAt(1) as TextView).text =
                if (item.url + item.series in favKeys) "★ ${item.name}" else item.name
            return cell
        }
    }

    private lateinit var restartButton: Button
    private val players = arrayOf("Lettore interno", "MX Player", "VLC", "Scegli ogni volta")

    private fun settings() {
        AlertDialog.Builder(this).setTitle("Impostazioni: lettore video")
            .setSingleChoiceItems(players, prefs.getInt("player", 0)) { dialog, i ->
                prefs.edit().putInt("player", i).apply()
                dialog.dismiss()
            }.show()
    }

    private fun openExternal(item: Item) {
        val choice = prefs.getInt("player", 0)
        val packages: List<String?> = when (choice) {
            1 -> listOf("com.mxtech.videoplayer.pro", "com.mxtech.videoplayer.ad")
            2 -> listOf("org.videolan.vlc")
            else -> listOf(null)
        }
        for (name in packages) {
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(item.url), "video/*")
                .putExtra("title", item.name)
            val target = if (name == null) Intent.createChooser(intent, "Apri con") else intent.setPackage(name)
            if (runCatching { startActivity(target) }.isSuccess) return
        }
        say("${players[choice]} non è installato: uso il lettore interno")
        play(item); setFull(true)
    }

    private fun isVod(item: Item?): Boolean {
        val u = item?.url?.lowercase() ?: return false
        return u.startsWith("file:") || "/movie/" in u || "/series/" in u ||
            listOf(".mp4", ".mkv", ".avi").any { u.endsWith(it) }
    }

    private fun restart() { player.seekTo(0); player.play() }

    private fun chooseFormat() {
        AlertDialog.Builder(this).setTitle("Formato video")
            .setSingleChoiceItems(formats.toTypedArray(), prefs.getInt("format", 0)) { dialog, i ->
                prefs.edit().putInt("format", i).apply()
                applyFormat()
                dialog.dismiss()
            }.show()
    }

    // 0 originale, 1-3 proporzioni fisse, 4 riempie il riquadro, 5 ingrandisce.
    private fun applyFormat() {
        val format = prefs.getInt("format", 0)
        var w = -1
        var h = -1
        val ratio = listOf(16f / 9f, 4f / 3f, 21f / 9f).getOrNull(format - 1)
        if (ratio != null && stage.width > 0 && stage.height > 0) {
            w = stage.width
            h = (w / ratio).toInt()
            if (h > stage.height) { h = stage.height; w = (h * ratio).toInt() }
        }
        video.resizeMode = when (format) { 0 -> 0; 5 -> 4; else -> 3 }
        video.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
    }

    private fun setFull(value: Boolean) {
        full = value
        formatButton.visibility = if (value) View.VISIBLE else View.GONE
        restartButton.visibility = if (value && isVod(playing)) View.VISIBLE else View.GONE
        if (!value) { player.stop(); playing = null }
        stage.visibility = if (value) View.VISIBLE else View.GONE
        val visibility = if (value) View.GONE else View.VISIBLE
        panel.visibility = visibility; catList.visibility = visibility; toolbar.visibility = visibility
        if (value) video.requestFocus() else list.requestFocus()
    }

    private fun showHome() {
        request++; loading.visibility = View.GONE; endRefresh()
        player.stop(); playing = null; setFull(false); updateTimes()
        browse.visibility = View.GONE; home.visibility = View.VISIBLE
    }

    override fun onBackPressed() {
        val up = parent
        when {
            full -> setFull(false)
            up != null -> show(title.tag as String, up)
            browse.visibility == View.VISIBLE -> showHome()
            else -> super.onBackPressed()
        }
    }

    // A schermo intero: su e giù cambiano canale, OK mette in pausa.
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (full && e.action == KeyEvent.ACTION_DOWN) when (e.keyCode) {
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (isVod(playing)) { restart(); return true }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { zap(-1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { zap(1); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (e.repeatCount == 0) { if (player.isPlaying) player.pause() else player.play() }
                return true
            }
        }
        return super.dispatchKeyEvent(e)
    }

    private fun zap(step: Int) {
        val i = shown.indexOf(playing)
        if (i < 0) return
        val next = shown[(i + step + shown.size) % shown.size]
        if (next.series.isEmpty()) { play(next); say(next.name) }
    }

    override fun onStop() { super.onStop(); player.pause() }
    override fun onDestroy() { player.release(); super.onDestroy() }
    private fun say(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    // All'avvio ricarica la lista salvata.
    private fun reload() {
        when (source) {
            "x" -> fetch("live") { updated(0) }
            "m3u" -> load({ parse(get(pref("url"))) }) { playlist = it; say("Lista aggiornata") }
            "file" -> load({ readFile(Uri.parse(pref("file"))) }) { playlist = it; say("Lista aggiornata") }
        }
    }

    private fun section(i: Int) {
        current = i
        if (source.isEmpty()) { playlists(); return }
        if (source == "x") { fetch(KINDS[i]) { if (pref("upd$i${pref("nome")}").isEmpty()) updated(i); show(TITLES[i], it) }; return }
        val items = playlist.filter {
            val u = it.url.lowercase()
            val kind = when {
                "/series/" in u -> 2
                "/movie/" in u || u.endsWith(".mp4") || u.endsWith(".mkv") || u.endsWith(".avi") -> 1
                else -> 0
            }
            kind == i
        }
        if (playlist.isEmpty()) reload() else show(TITLES[i], items)
    }

    private fun addPassword(box: LinearLayout, field: EditText) {
        var visible = false
        val line = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        line.addView(field, LinearLayout.LayoutParams(0, -2, 1f))
        val eye = button("", 1f) {}
        fun update() {
            field.transformationMethod = if (visible) null
                else android.text.method.PasswordTransformationMethod.getInstance()
            field.setSelection(field.text.length)
            eye.foreground = Eye(visible)
            eye.foregroundGravity = Gravity.FILL
            eye.contentDescription = if (visible) "Nascondi password" else "Mostra password"
        }
        eye.setOnClickListener { visible = !visible; update() }
        update()
        line.addView(eye, LinearLayout.LayoutParams(dp(52), dp(44)))
        box.addView(line)
    }

    private fun ask(heading: String, fields: List<String>, done: (List<String>) -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val inputs = fields.map { f -> EditText(this).apply {
            hint = when (f) {
                "nome" -> "Qualsiasi nome"; "utente" -> "Nome utente"; "password" -> "Password"
                "server" -> "http://server:porta"; else -> "Indirizzo lista M3U"
            }; setSingleLine()
            if (f == "password") inputType = 129
            if (f == "password") addPassword(box, this) else box.addView(this)
        } }
        AlertDialog.Builder(this).setTitle(heading).setView(box).setPositiveButton("Salva") { _, _ ->
            val values = inputs.map { it.text.toString().trim() }
            fields.zip(values).forEach { save(it.first, it.second) }
            done(values)
        }.show()
    }

    private var current = -1
    private val keys = listOf("source", "nome", "server", "utente", "password", "url", "file")

    private fun lists(): List<JSONObject> = JSONArray(pref("lists").ifEmpty { "[]" }).objects()
    private fun writeLists(items: List<JSONObject>) = save("lists", JSONArray(items).toString())

    private fun storeList(name: String) {
        val items = lists().toMutableList()
        val title = name.ifEmpty { "Lista ${items.size + 1}" }
        save("nome", title); save("source", source)
        val entry = JSONObject()
        keys.forEach { entry.put(it, pref(it)) }
        val i = items.indexOfFirst { it.optString("nome") == title }
        if (i < 0) items.add(entry) else items[i] = entry
        writeLists(items)
    }

    private fun forget() {
        request++; loading.visibility = View.GONE; endRefresh()
        cache.clear(); playlist = listOf(); player.stop(); playing = null
    }

    private fun activate(entry: JSONObject) {
        forget()
        keys.forEach { save(it, entry.optString(it)) }
        reload()
        say("Playlist: ${entry.optString("nome")}")
    }

    private fun playlists() {
        val items = lists()
        val names = items.map {
            val n = it.optString("nome")
            if (n == pref("nome")) "●  $n" else "○  $n"
        }
        val dialog = AlertDialog.Builder(this).setTitle("Le tue playlist")
            .setItems((names + "＋  Aggiungi playlist").toTypedArray()) { _, i ->
                if (i < items.size) activate(items[i]) else addPlaylist()
            }
        if (items.isNotEmpty()) dialog.setNeutralButton("Elimina...") { _, _ ->
            AlertDialog.Builder(this).setTitle("Quale eliminare?")
                .setItems(names.toTypedArray()) { _, i ->
                    val rest = items.filterIndexed { n, _ -> n != i }
                    writeLists(rest)
                    if (items[i].optString("nome") == pref("nome")) {
                        if (rest.isNotEmpty()) activate(rest[0])
                        else { forget(); keys.forEach { save(it, "") } }
                    }
                }.show()
        }
        dialog.show()
    }

    private fun addPlaylist() {
        AlertDialog.Builder(this).setTitle("Aggiungi playlist")
            .setItems(arrayOf("Xtream Codes", "Indirizzo M3U", "File M3U")) { _, i ->
                when (i) { 0 -> login(); 1 -> askM3u(); else -> pickFile() }
            }.show()
    }

    private fun added(type: String, name: String) {
        forget()
        save("source", type); storeList(name); reload()
    }
    private fun login() = ask("Nuova playlist Xtream", listOf("nome", "utente", "password", "server")) {
        added("x", it[0])
    }
    private fun askM3u() = ask("Nuova playlist M3U", listOf("nome", "url")) { added("m3u", it[0]) }
    private fun pickFile() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 1)
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        save("file", uri.toString())
        added("file", "File ${lists().size + 1}")
    }

    private fun <T> load(work: () -> T, done: (T) -> Unit) {
        val n = ++request
        endRefresh()
        loadingText.text = "Connessione..."; bar.isIndeterminate = true
        loading.visibility = View.VISIBLE
        thread {
            val result = runCatching(work)
            runOnUiThread {
                if (n == request && !isDestroyed) { loading.visibility = View.GONE; endRefresh() }
                if (n == request && !isDestroyed)
                    result.mapCatching(done).onFailure { say("Caricamento non riuscito. Controlla i dati.") }
            }
        }
    }

    private fun get(url: String, report: Boolean = true): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 60000
        val total = c.contentLength.toLong()
        val out = java.io.ByteArrayOutputStream()
        c.inputStream.use { input ->
            val buffer = ByteArray(65536)
            var shownAt = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (report && System.currentTimeMillis() - shownAt > 200) {
                    shownAt = System.currentTimeMillis()
                    progress(out.size().toLong(), total)
                }
            }
        }
        return out.toString("UTF-8")
    }

    private fun readFile(uri: Uri) =
        parse(contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() })

    private fun parse(text: String): List<Item> {
        val out = mutableListOf<Item>()
        var info: String? = null
        for (line in text.lineSequence().map { it.trim() }) {
            if (line.startsWith("#EXTINF")) info = line
            else if (info != null && line.isNotEmpty() && !line.startsWith("#")) {
                val name = info.replace(Regex("\"[^\"]*\""), "").substringAfter(',', "Senza nome")
                val g = Regex("group-title=\"([^\"]*)\"").find(info)?.groupValues?.get(1) ?: "Altro"
                val logo = Regex("tvg-logo=\"([^\"]*)\"").find(info)?.groupValues?.get(1) ?: ""
                out.add(Item(name, g, line, icon = logo)); info = null
            }
        }
        return out
    }

    private val host get() = pref("server").trimEnd('/')
    private fun api(action: String) = "$host/player_api.php?username=${Uri.encode(pref("utente"))}" +
        "&password=${Uri.encode(pref("password"))}&action=$action"
    private fun stream(kind: String, id: String, ext: String) =
        "$host/$kind/${Uri.encode(pref("utente"))}/${Uri.encode(pref("password"))}/$id.$ext"
    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    private fun download(kind: String): List<Item> {
        val categories = JSONArray(get(api("get_${kind}_categories"))).objects()
        catOrder[kind] = categories.map { it.getString("category_name") }
        val names = categories.associate { it.getString("category_id") to it.getString("category_name") }
        val action = if (kind == "series") "get_series" else "get_${kind}_streams"
        return JSONArray(get(api(action))).objects().map {
            val g = names[it.optString("category_id")] ?: "Altro"
            val id = it.optString(if (kind == "series") "series_id" else "stream_id")
            val url = when (kind) {
                "live" -> stream("live", id, "m3u8")
                "vod" -> stream("movie", id, it.optString("container_extension", "mp4"))
                else -> ""
            }
            Item(it.optString("name"), g, url, if (kind == "series") id else "",
                it.optString(if (kind == "series") "cover" else "stream_icon"),
                it.optString(if (kind == "series") "last_modified" else "added").toLongOrNull() ?: 0L)
        }
    }

    private fun fetch(kind: String, done: (List<Item>) -> Unit) {
        val saved = cache[kind]
        if (saved != null) { done(saved); return }
        load({ download(kind) }) { cache[kind] = it; done(it) }
    }

    private val adult = Regex("adult|xxx|porn|erotic|18\\s*\\+|\\+\\s*18", RegexOption.IGNORE_CASE)
    private fun isAdult(group: String) = adult.containsMatchIn(group)

    private fun play(item: Item) {
        playing = item
        player.setMediaItem(MediaItem.fromUri(item.url)); player.prepare(); player.play()
    }

    private fun open(item: Item) {
        remember(item)
        if (item.series.isEmpty()) {
            if (prefs.getInt("player", 0) != 0 && item.url.startsWith("http")) openExternal(item)
            else { play(item); setFull(true) }
            return
        }
        val back = all
        val previous = heading
        load({
            val seasons = JSONObject(get(api("get_series_info") + "&series_id=${item.series}")).getJSONObject("episodes")
            seasons.keys().asSequence().toList().flatMap { s ->
                seasons.getJSONArray(s).objects().map {
                    Item(it.optString("title"), "Stagione $s",
                        stream("series", it.getString("id"), it.optString("container_extension", "mp4")))
                }
            }
        }) { show(item.name, it); parent = back; title.tag = previous; applyMode() }
    }

    private fun show(heading: String, items: List<Item>) {
        this.heading = heading; title.text = heading; all = items; parent = null; group = null
        home.visibility = View.GONE; browse.visibility = View.VISIBLE
        search.setText(""); search.visibility = View.GONE; catSearch.setText(""); fillCategories(); render(); applyMode(); list.requestFocus()
    }

    private fun favoriteItems(): List<Item> {
        val a = JSONArray(pref("fav").ifEmpty { "[]" })
        return a.objects().map {
            Item(it.getString("n"), it.getString("g"), it.getString("u"), it.optString("s"), it.optString("i"))
        }
    }
    private fun favorites() { current = -1; show("Preferiti", favoriteItems()) }

    private fun toggleFavorite(item: Item) {
        val items = favoriteItems().toMutableList()
        val removed = items.removeAll { it.url == item.url && it.series == item.series }
        if (!removed) items.add(item)
        save("fav", JSONArray(items.map {
            JSONObject().put("n", it.name).put("g", it.group).put("u", it.url).put("s", it.series).put("i", it.icon)
        }).toString())
        say(if (removed) "Rimosso dai preferiti" else "Aggiunto ai preferiti")
        if (heading == "Preferiti") all = items
        render()
    }

    private fun menu(item: Item) {
        if (heading == "Registrazioni") {
            AlertDialog.Builder(this).setTitle("Eliminare la registrazione?")
                .setPositiveButton("Elimina") { _, _ ->
                    player.stop(); playing = null
                    Uri.parse(item.url).path?.let { java.io.File(it).delete() }
                    recordings()
                }.setNegativeButton("Annulla", null).show()
            return
        }
        AlertDialog.Builder(this).setTitle(item.name)
            .setItems(arrayOf("Preferiti: aggiungi o togli", "Registra")) { _, i ->
                when {
                    i == 0 -> toggleFavorite(item)
                    item.url.isEmpty() -> say("Apri prima la serie")
                    else -> record(item)
                }
            }.show()
    }

    private fun record(item: Item) {
        val path = item.url.substringBefore('?').lowercase()
        if (listOf(".mp4", ".mkv", ".avi").any { path.endsWith(it) }) { say("Si registrano solo i canali in diretta"); return }
        if (Recorder.active) { say("C'è già una registrazione in corso"); return }
        // Per i canali Xtream si registra il flusso .ts.
        val url = if (source == "x" && item.url.startsWith("$host/live/")) item.url.removeSuffix(".m3u8") + ".ts" else item.url
        val minutes = listOf(30, 60, 120, 180)
        AlertDialog.Builder(this).setItems(minutes.map { "$it minuti" }.toTypedArray()) { _, i ->
            player.stop(); playing = null
            val intent = Intent(this, Recorder::class.java)
                .putExtra("url", url).putExtra("name", item.name).putExtra("minutes", minutes[i])
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
            say("Registrazione avviata")
        }.show()
    }

    private fun stopRecording() {
        if (Recorder.active) { Recorder.stop = true; say("Chiusura della registrazione...") }
        else say("Nessuna registrazione in corso")
    }

    private fun recordings() {
        current = -1
        val files = getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES)?.listFiles().orEmpty()
        show("Registrazioni", files.sortedByDescending { it.lastModified() }
            .map { Item(it.nameWithoutExtension, "Registrazioni", Uri.fromFile(it).toString()) })
    }

    private var groups = listOf<Triple<String?, String, Int>>()
    private val catOrder = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    private fun recent(): List<String> {
        val a = JSONArray(pref("recent").ifEmpty { "[]" })
        return (0 until a.length()).map { a.getString(it) }
    }
    private fun remember(item: Item) {
        val key = item.url + item.series
        save("recent", JSONArray((listOf(key) + (recent() - key)).take(200)).toString())
    }

    private fun items(which: String?): List<Item> = when (which) {
        null -> all.sortedBy { isAdult(it.group) }
        "§fav" -> { val keys = favoriteItems().map { it.url + it.series }.toSet(); all.filter { it.url + it.series in keys } }
        "§recent" -> { val byKey = all.associateBy { it.url + it.series }; recent().mapNotNull { byKey[it] }.take(30) }
        "§new" -> all.filter { it.added > 0 }.sortedByDescending { it.added }.take(30)
        else -> all.filter { it.group == which }
    }

    private fun fillCategories() {
        val counts = all.groupingBy { it.group }.eachCount()
        val provider = if (source == "x" && current >= 0 && parent == null) catOrder[KINDS[current]].orEmpty() else listOf()
        val names = (provider + all.map { it.group }).distinct().filter { it in counts }.sortedBy { isAdult(it) }
        val special = mutableListOf<Triple<String?, String, Int>>(
            Triple(null, "TUTTO", all.size),
            Triple("§fav", "FAVORITI", items("§fav").size),
            Triple("§recent", if (current == 0) "CRONOLOGIA CANALI" else "VISTI DI RECENTE", items("§recent").size))
        if (current == 1 || current == 2) special.add(Triple("§new", "AGGIUNTO RECENTEMENTE", items("§new").size))
        val q = catSearch.text.toString()
        groups = (special + names.map { Triple<String?, String, Int>(it, it, counts[it] ?: 0) })
            .filter { it.second.contains(q, true) }
        catList.adapter = object : BaseAdapter() {
            override fun getCount() = groups.size
            override fun getItem(i: Int) = groups[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, p: android.view.ViewGroup): View {
                val line = old as? LinearLayout ?: LinearLayout(this@MainActivity).apply {
                    setPadding(dp(10), dp(11), dp(8), dp(11))
                    addView(TextView(context).apply {
                        setTextColor(Color.WHITE); textSize = 13f; setSingleLine()
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(TextView(context).apply { setTextColor(Color.WHITE); textSize = 13f })
                }
                (line.getChildAt(0) as TextView).text = groups[i].second
                (line.getChildAt(1) as TextView).text = groups[i].third.toString()
                line.setBackgroundColor(if (groups[i].first == group) 0xFF7E22CE.toInt() else Color.TRANSPARENT)
                return line
            }
        }
    }

    private fun render() {
        val q = search.text.toString()
        shown = items(group).filter { it.name.contains(q, true) }
        favKeys = favoriteItems().map { it.url + it.series }.toSet()
        val position = list.firstVisiblePosition
        adapter.notifyDataSetChanged()
        list.setSelection(position)
    }

    private fun checkUpdate() {
        if (BuildConfig.REPO.isEmpty()) return
        thread {
            runCatching {
                val r = JSONObject(get("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest", false))
                val tag = r.getString("tag_name")
                if (tag == "v${BuildConfig.VERSION_NAME}") return@thread
                val apk = r.getJSONArray("assets").getJSONObject(0).getString("browser_download_url")
                runOnUiThread {
                    if (!isFinishing) AlertDialog.Builder(this).setTitle("È disponibile la versione $tag")
                        .setPositiveButton("Scarica") { _, _ -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(apk))) }
                        .setNegativeButton("Più tardi", null).show()
                }
            }
        }
    }
}

// Icona "cambia playlist": due persone tra due frecce.
class SwitchUsers : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    override fun draw(canvas: android.graphics.Canvas) {
        val u = minOf(bounds.width(), bounds.height()) / 24f
        canvas.save()
        canvas.translate(bounds.exactCenterX() - 12 * u, bounds.exactCenterY() - 12 * u)
        for (x in listOf(8f, 16f)) {
            canvas.drawCircle(x * u, 9.5f * u, 2.5f * u, paint)
            canvas.drawArc((x - 3.8f) * u, 12.5f * u, (x + 3.8f) * u, 19f * u, 180f, 180f, true, paint)
        }
        fun arrow(from: Float, to: Float, y: Float) {
            paint.strokeWidth = 1.5f * u
            canvas.drawLine(from * u, y * u, to * u, y * u, paint)
            val back = if (to > from) to - 2.5f else to + 2.5f
            canvas.drawLine(to * u, y * u, back * u, (y - 2f) * u, paint)
            canvas.drawLine(to * u, y * u, back * u, (y + 2f) * u, paint)
        }
        arrow(6f, 18f, 4f)
        arrow(18f, 6f, 20f)
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

// Sfondo rosso con fasce diagonali in stile sportivo.
class Stripes : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun draw(canvas: android.graphics.Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        paint.shader = android.graphics.LinearGradient(0f, 0f, w, h,
            intArrayOf(0xFF150A2E.toInt(), RED, 0xFF1B1040.toInt()), null, android.graphics.Shader.TileMode.CLAMP)
        canvas.drawRect(bounds, paint)
        paint.shader = null
        fun band(x: Float, width: Float, color: Int) {
            paint.color = color
            val path = android.graphics.Path()
            path.moveTo(x, h); path.lineTo(x + h * 0.7f, 0f)
            path.lineTo(x + h * 0.7f + width, 0f); path.lineTo(x + width, h); path.close()
            canvas.drawPath(path, paint)
        }
        band(w * 0.52f, w * 0.12f, 0x55000000)
        band(w * 0.66f, w * 0.025f, 0x9022D3EE.toInt())
        band(w * 0.71f, w * 0.008f, 0x90EC4899.toInt())
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
}

// Intro di 15 secondi, uguale a quella della web app. Un tocco (o OK) la salta.
class Intro(context: android.content.Context, private val done: (View) -> Unit) : View(context) {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val logo = android.graphics.BitmapFactory.decodeResource(resources, R.drawable.logo)
    private val head = android.util.Base64.decode(HEAD.joinToString(""), android.util.Base64.DEFAULT)
        .let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
    private var start = 0L
    private var finished = false
    private val end = Runnable { finish() }

    init {
        isFocusable = true; isFocusableInTouchMode = true
        setOnClickListener { finish() }
        postDelayed(end, 15000)
    }
    private fun finish() { if (!finished) { finished = true; removeCallbacks(end); done(this) } }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); requestFocus() }

    private fun box(c: android.graphics.Canvas, l: Float, t: Float, w: Float, h: Float, color: Int, r: Float = 0f) {
        p.style = android.graphics.Paint.Style.FILL; p.color = color
        c.drawRoundRect(l, t, l + w, t + h, r, r, p)
    }
    private fun dot(c: android.graphics.Canvas, x: Float, y: Float, r: Float, color: Int) {
        p.style = android.graphics.Paint.Style.FILL; p.color = color; c.drawCircle(x, y, r, p)
    }
    private fun line(c: android.graphics.Canvas, color: Int, width: Float, vararg v: Float) {
        p.style = android.graphics.Paint.Style.STROKE; p.color = color; p.strokeWidth = width
        p.strokeCap = android.graphics.Paint.Cap.ROUND; p.strokeJoin = android.graphics.Paint.Join.ROUND
        val path = android.graphics.Path()
        path.moveTo(v[0], v[1])
        for (i in 2 until v.size step 2) path.lineTo(v[i], v[i + 1])
        c.drawPath(path, p)
    }
    private fun rgb(hex: Long) = (0xFF000000L or hex).toInt()
    private fun rnd(n: Int) = (kotlin.math.abs(kotlin.math.sin(n * 127.1)) * 43758.5 % 1).toFloat()

    // Palazzo popolare: balconi, persiane, panni stesi, condizionatori e antenne.
    private fun building(c: android.graphics.Canvas, px: Float, i: Int) {
        val top = 285f - (5 + i % 2) * 40
        box(c, px, top, 196f, 285 - top, rgb(longArrayOf(0xB9826A, 0xC4A97D, 0xA9A39A, 0xB56F5D)[i % 4]))
        box(c, px, top - 6, 200f, 8f, rgb(0x6D5A52))
        line(c, rgb(0x333333), 2f, px + 40, top - 6, px + 40, top - 30, px + 28, top - 30, px + 52, top - 30)
        for (f in 0 until 5 + i % 2) for (k in 0..2) {
            val a = px + 18 + k * 62
            val b = top + 8 + f * 40
            val n = rnd(i * 31 + f * 7 + k)
            box(c, a - 2, b - 2, 30f, 30f, rgb(0xE5DED2))
            box(c, a, b, 26f, 28f, rgb(if (n > .7f) 0xFFD983 else 0x2C3444))
            if (n < .35f) {
                box(c, a, b, 12f, 28f, rgb(0x3F6B57))
                for (s in 4 until 28 step 5) line(c, rgb(0x2B4A3C), 1f, a, b + s, a + 12, b + s)
            }
            if ((f + k + i) % 2 != 0) {
                box(c, a - 8, b + 28, 42f, 4f, rgb(0x776B66))
                for (s in -8..34 step 6) line(c, rgb(0x2E2E33), 1f, a + s, b + 16, a + s, b + 30)
                line(c, rgb(0x2E2E33), 2f, a - 8, b + 16, a + 34, b + 16)
            }
            if (n > .82f) {
                line(c, rgb(0xDDDDDD), 1f, a - 10, b + 17, a + 38, b + 17)
                longArrayOf(0xE11D48, 0xF8FAFC, 0x0EA5E9).forEachIndexed { j, col ->
                    box(c, a - 6 + j * 14, b + 17, 9f, 13f, rgb(col))
                }
            }
            if (n > .55f && n < .64f) box(c, a + 30, b + 12, 14f, 10f, rgb(0xD5D8DA), 2f)
        }
        box(c, px + 84, 247f, 30f, 38f, rgb(0x4A352E))
    }

    private fun kid(c: android.graphics.Canvas, px: Float, py: Float, i: Int, t: Float) {
        val col = rgb(longArrayOf(0xEF4444, 0x22D3EE, 0xF59E0B, 0x84CC16, 0xE5E7EB)[i % 5])
        val g = kotlin.math.sin(t * 5 + i * 2)
        line(c, rgb(0x1F2937), 7f, px - 5, py - 34, px - 7, py)
        line(c, rgb(0x1F2937), 7f, px + 5, py - 34, px + 7, py)
        box(c, px - 11, py - 66, 22f, 36f, col, 8f)
        line(c, col, 6f, px - 9, py - 60, px - 18, py - 46)
        line(c, col, 6f, px + 9, py - 60, px + 19, py - 52 - g * 8)
        dot(c, px, py - 77, 10f, rgb(0xE8A982))
        dot(c, px, py - 82, 9f, rgb(longArrayOf(0x241A17, 0x5B3A1E, 0x111111)[i % 3]))
    }

    private fun walker(c: android.graphics.Canvas, px: Float, t: Float) {
        val walking = t < 9f
        val s = if (walking) kotlin.math.sin(t * 5.5f) else .12f
        val bob = if (walking) kotlin.math.abs(kotlin.math.cos(t * 5.5f)) * 4 else 0f
        c.save(); c.translate(px, 338 - bob)
        for (d in floatArrayOf(-1f, 1f)) {
            val f = d * s * 34
            line(c, rgb(if (d < 0) 0x171226 else 0x241B3A), 21f, d * 7, -100f, d * 7 + f * .55f, -55f, f, -9f)
            line(c, rgb(0x22D3EE), 3f, d * 14, -100f, d * 14 + f * .55f, -55f, f + d * 6, -12f)
            box(c, f - 9, -12f, 30f, 12f, Color.WHITE, 6f)
            box(c, f - 9, -4f, 30f, 4f, rgb(0xEC4899), 2f)
        }
        line(c, rgb(0x4C1D95), 17f, -28f, -165f, -40 - s * 14, -128f, -34 - s * 26, -98f)
        dot(c, -34 - s * 26, -94f, 7f, rgb(0xF2B28C))
        box(c, -33f, -182f, 66f, 90f, rgb(0x6D28D9), 18f)
        box(c, -33f, -137f, 66f, 10f, rgb(0x22D3EE))
        box(c, -33f, -127f, 66f, 4f, rgb(0xEC4899))
        line(c, rgb(0xDDD6FE), 3f, 3f, -178f, 3f, -95f)
        line(c, rgb(0x7C3AED), 17f, 28f, -165f, 42 + s * 14, -128f, 36 + s * 26, -98f)
        line(c, rgb(0x22D3EE), 3f, 33f, -164f, 48 + s * 14, -128f)
        dot(c, 36 + s * 26, -94f, 7f, rgb(0xF2B28C))
        // Testa presa dal logo.
        p.style = android.graphics.Paint.Style.FILL; p.color = Color.BLACK
        c.drawBitmap(head, null, android.graphics.RectF(-58f, -288f, 50f, -162f), p)
        // Occhiali: coprono gli occhi, poi scendono sul naso.
        c.translate(0f, 17 * ((t - 9.4f) / 1.2f).coerceIn(0f, 1f))
        val lx = -13.2f
        val ly = -234.8f
        val rx = 16f
        val ry = -230f
        for ((ex, ey) in listOf(lx to ly, rx to ry)) {
            box(c, ex - 13, ey - 9, 26f, 17f, rgb(0x08080C), 7f)
            line(c, rgb(0x22D3EE), 2f, ex - 8, ey - 5, ex - 1, ey - 5)
        }
        line(c, rgb(0x08080C), 3f, lx + 12, ly - 4, rx - 12, ry - 4)
        line(c, rgb(0x08080C), 3f, lx - 12, ly - 4, -36f, -228f)
        c.restore()
    }

    override fun onDraw(c: android.graphics.Canvas) {
        if (start == 0L) start = android.os.SystemClock.uptimeMillis()
        val t = (android.os.SystemClock.uptimeMillis() - start) / 1000f
        val s = minOf(height / 360f, width / 300f)
        if (s <= 0f) return
        val w = width / s
        val h = height / s
        c.save(); c.translate(0f, height - 360 * s); c.scale(s, s)
        p.style = android.graphics.Paint.Style.FILL
        p.shader = android.graphics.LinearGradient(0f, 360 - h, 0f, 285f, rgb(0x150A2E), rgb(0xD9667F),
            android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(0f, 360 - h, w, 360f, p)
        p.shader = null
        val move = minOf(t, 9f) * 34
        var i = (move * .6f / 200).toInt()
        while (i * 200 - move * .6f < w) { building(c, i * 200 - move * .6f, i); i++ }
        box(c, 0f, 285f, w, 35f, rgb(0x8B8790))
        box(c, 0f, 320f, w, 40f, rgb(0x3A3842))
        line(c, rgb(0xD1D5DB), 3f, 0f, 320f, w, 320f)
        for (g in 0 until 5) {
            val px = 90 + g * 260 - move
            if (px < -100 || px > w + 100) continue
            floatArrayOf(-28f, 6f, 38f).forEachIndexed { j, o -> kid(c, px + o, 306f + j % 2 * 5, g * 3 + j, t) }
            val say = listOf("Ciao N'bare", "Ciao Vita", "N'Bare - N'bare")[(g + (t / 2).toInt()) % 3]
            p.textSize = 12f; p.textAlign = android.graphics.Paint.Align.CENTER; p.isFakeBoldText = true
            val bw = p.measureText(say) + 18
            box(c, px + 1 - bw / 2, 194f, bw, 22f, Color.WHITE, 10f)
            p.color = rgb(0x111111); c.drawText(say, px + 1, 209f, p)
        }
        walker(c, minOf(w / 2, -60 + (w / 2 + 60) * t / 5), t)
        if (t > 11.5f) {
            val a = minOf(1f, (t - 11.5f) / 1.2f)
            val n = minOf(w * .8f, 250f) * (.7f + .3f * a)
            box(c, 0f, 360 - h, w, h, Color.argb((a * 255).toInt(), 13, 6, 32))
            p.color = Color.argb((a * 255).toInt(), 255, 255, 255)
            val cy = 360 - h / 2
            c.drawBitmap(logo, null, android.graphics.RectF(w / 2 - n / 2, cy - n / 2, w / 2 + n / 2, cy + n / 2), p)
        }
        c.restore()
        if (!finished) postInvalidateOnAnimation()
    }
}

// Volto del logo (PNG).
private val HEAD = listOf(
    "iVBORw0KGgoAAAANSUhEUgAAAQ4AAAE7CAMAAAAb2J+JAAABIFBMVEX6lHnnZXFRMlcmEjL8xaGdU2LwoIk2JknZPG6JX5BwSGRNIDfx6evrNpGaNGPoOZOO3ONcHVl4WYQbDS/kYIhjHG6c2t2WLm6vm50yGEtrzt/9u5KwhXgbETRXG2WGIox2J5FYlqzQpZ00UGzgQ5SrMnd84OYjFTVptclKcYtooK7YO2/JOoi6NoEyS2K1xMNcm69aUmPXOnCkNHe7OIOaU1/MQoxeLIdLcIe0qqbPRnLEvNFMIzirUoeysbJZb5NWgpl3u8ilRG2yu8W1wb7lq6AZL0s0GkYsSGFjQjxnrsKHMTmwO4K3VHM7bYQ9a4JUOD9fMj9DSlm7QIG4foKVsbqyqsa6wLzFVHPAxcfJxcEqGkL9u5IaEDJELFMZDS7aHMRqAAAAYHRSTlP+/v38/v78/P7+/f38//4W/o78GP4bGIjtmRIe/6BcEBpWn5ogZP9bIYzvEFNd21QcqFgZ/5VWWFyMIOtmZ18ggf8d4FhZHF4K/0z/imwEXByACCCzBLfndChYAP7+/v7bNqI2AAAxvElEQVR42u2dCWPbxrWowRliRgJs0pLoaIlkx44dO6nTJDdNm/R2u23vvrx9JUH8/3/x5myzYCFBEpTsPKOtK9uSTH46+zlzJlt+fKIn+4jgI46POD7i+IjjI46fEY65e76+dM8ZP/Dx5Wv44/n3/z/hgDf8+vJMqXXXo9xzefn18++fXVz8XHE8/f7P/23Oz9eXPSBSKms1O3NELn6OON5ofOAnv97lUer63oDcI467OjyV1tbuQOT6zcXPGQc9DokClRgIhIlcvHlzNP25Z2WJBcQ9QGQTDpXozB0yuLhz+mYDnQ8Vxyt4/u3yUq0JC+IgIgMfUJmLO/d1FgzQ9ZsPE8c8Ci8UP2trdQVMHJW62gEI0KiJx3d//KcPCwdz6PYlwASRkBkZCEQjjhp52C/ffjg45vN3m6ILReGWQ9IHpPNrlSWjg59tP/+Xtx8CDog5z9T2MIt+ZSJ262fjF9iqks8GAbl533GgWKx3e5DIUBuiwQJXJF3287c37zGOfVgwEVvVu/DQbJXti5v3Fcd8vicLtgtab7YcMQ9yLy6vGZFH9v7AYDsyCMfa1hR+4OeNZ0CyUWGsx3vgx76RBzgY8eD2u5v3DMfBkqEavyuKLfJRQfQh7D6/ea9wzL9Wh4pD+vadcJyfFt28lAQgbHrBhIzDI3tQPQlRGryj8wBEkYCcpkACOfxrF9JqVClQrHF4jIJj/loFb9l8ugp/HkRxSgzIRxT+3bPhUKcMpCF6RYEWFMVDyXcdg0c2hmicMYgogYe8wpc1oNZjiQCQKM7PvWFQTgLcW2bDqeDdJ+WycwKiVFoYOS/EvchXjuNfssNhvFZWEnZKJxhH+kAFDJkoIuLeJSFR8I5PT89FHM7VOs50EBcLTyRgJDQanK1XrxHij+xAFvPLMhKCGquhoib4myqAonKPFSLAoJCPTvl3pB5YAGA9E/FR63NGhh+fYoiiKx2xs//yoDi+Pyu9frh4Us06M3kEUwXpqbgCxhjgnQoQIIKSAmmdXUc8gARbVgpFT8/Z29rI4xxsPg7CcQEsQCTOLl+/+nW+scoH5R7RICQSgACR89PkgdDbp/wF/1FBpIj5uahLLB7qUPNxKA6t1eXX81evXp9tbJeInGgWEknnBch5cdrioTmJ9zxYmsi0uN/g31VVFNa79OVBcZSXUPDamMOiaKuOAhg5yaZctHiwxwEQLEvrtXdCEIxpFbnwA9XlIBxPv5/Pl/N3Z1tCrdigYP3LO2MCUnTycG/WSZFm/xz/DVqNNSIj60GSQbWhFw/paOfzr8+2h56qKNibFhBheKWRkqBIyLkqIllxn1qHOLwhOmxYUYYsY0Yc1zcPhmMehaN9iUjRUgZ0l8GK6GAt0csEYVFYF60j/4JfzqoEgDDawO+gJCg5LBg7BMe2tI3VJJKO8IOHUo8EbTbYVI5Jzj2PmoEpz8MHZmJGEJg69eb6YXBwbN5f5vUtFURStEREWR/GW0UBGMXjoAJCB8MaHfkXdriniOOcKmMWHa+Ix4sHwLG9vMGZWpe6eJ3BejH8V69ZS5Sv/RREh3iAcrDMFBK4w28pc9GoTIrdMjqXizdv3t4fjm1GA0n0gQi+A50MBWcYu3svqhiIuCEqE3s/W4jfRTOE6uZ+B2Espi7L/7h4U1X7+NxsT9HY3YKyoeSncA+8NWoowKOp4qMi16zgx2/pb1GFRJ+8IeHIFI2HEw+7PsdQ/VuwS/sY1ewIJnStenTkPDIpUsdBa0nhO2Qf6IlDoAKFDS08WCowyi18COLsS6UxDjl3wnEKrai3N5AQWPunm+PjmL+63KHapYqiGVzFPKTIx718/isd0jLng0g8yN8WjEOtGTZ8A41/CapjnQVxf/vihgqpu2f8O+OYv1Pbyr7BksqHjegqooFvTVxuxTxs1I9THH1wkuOLHyoEZBbrBlBBcb/At//u5nOSJ/v2yDjmrxtvnwob2yebApPzRDbwQ+1LRlT31BKu0jvXOPZA8YngYB4Y5GJlCS0rmRb7FnFAS/vmqDjYhkrIQ9WdxgRPd6VUqTjYws+Lisec10kraR160muSFjQvpC7y1QUrH+CoCQdbWvviS8Kxc4Es25sGVwRb00xS7UmH4jga47ogfwMbmkuhYIbjYhiNWimDsjXFcExx5KqV1FHRF1urIuP6JeOwu8aoO+HwcaiilKN3SEXSND8ChlC8DcWWCmdfknqFSqsm8UDt5y+wnPHht6DSuzO3yuOAVxJwuO+POCzg2M3bZvvQcO80lLSaNZ5YTrRMxdWcvtq4dAVa4DsDMQ/pwSIPP/NDsYkkQlZjGNvGoYDZl/izwudYOJiG1e15Lm6cpJm8n9tgt1FL7TgEJ5DHcdED35SME2L8LrEZtxDEskjbHloKQVkqNLLnGNmRtREcL46Dw9FAL0ItFKvagWgr6kKdUPIlVR06DCHB034yAe0FByAkHjXZQxaPmiyL5IQQtSmRjqrGEBbExQoOtOR2N+eS7UZDsw43NSMJreL0tSAZSPouOOdjPQ9405Y+qqVNY1XQDy8eoj5UNdAgQ4SjIhwFag9oETXo+Hl7BBzOp3gYOumuJjw6YnMUEbY2XEevyAzL9E4l/rUKvTvL1kN4sHPx6gJ/YDGItwRuragGonDqnaUD/PFO2pLtQINajdqq3vaz1DZSKBQ76KhN53tQgQfYZUvBGJdRBQBZbE8nGA9O6AXHOVbI1hXhcD80y+Wx0XHM35FtqzuMRlz6Uo04lKkUSlSGTIgXEwZCf2NlBo4+zXIqKzyqWDx8mcMLDsmn0xUcgrFhDnGn4vowHK/UmgMNtaX6JUFpiDgxUpBcJOiL/IpALEdZKsKlndh7BGtvS/DdcixCbQfBga1bRbUAj8N9dzs2jldnJBt63Xs4yTaCUXjj0rgPj9V1VTeb2QBEeNg6KJMTj4iH1xYO4wkHfteKcbjfnUP+ggGemODxccwvSbv1TPX2G+tWv54H8DG9CvGoDa3aBIglgPCT9ryg5115e6r8p/OroDcuGQ11twpdMQ7LA7xQ/hgVx/zXmoT3VLXFwlpddT0cjHJgxUiwa9YyqRVFkKw6gZETLs8DfthBVFSKw1eH1tiZgT8lfwQvb2wc83clCv5sodpyoesGg/CTbyiFn2XwApLGIlo3eOggG1T98YJF4qHEjMQ4NEVulswKFpKU/XZEHELjV4uG51Axi2iqA+c66paFoJgiGE6JP+Qj+YLAoCF2NgiOlaIARW8BBxLDTJZNezUyju9/XWKVarFIh3ICDODQPu5nQ7feswjBRmxrJMGrtj0qgFK+JiiWlBRIc51EaNiRcVz8Hod7HI0ZF654iFGH8ab+EqEN0bkcbxK18UpVJ3LS+2BJI9IcxuGdNIdqFMD5KJlikDFwPP3HO/ecqZiGShJ8beNB",
    "yJ6xaZi7bwrIEFFoWWV4y3WsLQrnKFlXSH8oVww0OCT79uYfLgYeJuzHQe0vpPH48UyiLOXnwXtO37AQRaVfm1iSOpWFOjEuG51U/Amc5Gol0SoHZvCpISSkkN5++xbM8h9HwME0fhVlaVZLBtoYBVZcGNRc3qCCFtnYoBvJjOFGDDGO5qdYCka12GWsE1WUU/lXqklo7Nsf4Qf79iAczziZqsvHjx9L3xQzJ0zi/DQnH+Lio35dP2qvHLX/Wdd1G0PdTSY5Z1rFiQtR0P73UfFBaBCOGzjBWx2G45ppaEdDxf6EJSPIBg84bRT6hETKhz/Qhe6YRq2aWhJ8C+Fge2JDOBPqSqxU371AfzOoaLoJR8U0ZoFGHZXnFCcruhpuGVmH6jQspQAsnxTau59tj5MBCeoJh9CwEQ10MvZP1wTuEBxPr6lKN4torDUnTaGxaNtvoK56hMM71K63DH+VG5Mr3Qxmuw0MvX9tSd60skm+K7M0iONL9L7DhgqzDZbU/XMzNhzcZLIBxdpXdGKRb8CJB7NZMqT+p+WJZthVNslMXiaGM67FJ9qCOPirQ0hiYxpYki8wcIfq+s3+OJ5RdWMRhMNGh2nW/p/sUYnWzzNUwHRZ5HlmwpNN8jxXML+sy8w9ZqJCQFsXaz9FlhioEOrXUUSCtTIrc1a+jFbDH/9yfxxP4Wy3LhfsY1E2klKP7fAAW7TeoSjzHAG0Ho+Ff5uX/g0uJk0FomPWNvbCdSidoLcPQ3iq9mey98bx9BpjBqcpC9WkkUpG3W0i2iFW7UxlJ4nux1sRXU4mE1U3Q9kaX0LkhKVuYj2NirqdfjBgSKLfgwO8BRqOGTdk495zQ03q1Gt0GVWti6wbhTGr9PGfZrIcgTiMk2xSNqLZiqO9GIjPqoMdJU0DFgfgILcCqvK42UFQ61R0O8xmKtQotXkHixaINhPQGV1pJx4Tk2tx0nUHjpiHrrQ3HHR2G5syg1K5rCciJR+7aHVeQ3Vve+YlVfESLYMZRiJmYlBndGkACAhL3TgdU6fqQvWzyHBQwg+GTu8vHU/vOFURVYlmdVpWTWxo3WlHUDhS2RiEIpaTAtQFH5UcLQvRXFQ/05Vv8ypMpmuKUA5QlmcSnC+U70ZHyyJaYeamwBz+P6KxGwtBkhvCgRpTJTFMGrqHUiNHiNCu0RLF7+dZYuGQ5hqVwXWv0ejystxPq3SEY7Xn47ywBxJbjK4SJNaXQgvPh2d7xh1PRThCIks9AR1Cz7rTcjYiUY5A1eE0AhHwMQ0Dyu+71qG3p+tmeLzeNyoFtxKEww9vpIpSh15K+jOqU1MKv+TZKDgESBAQ/4/BZJ3KVWsRV/STUfvmLCQcJz5ZyflYVbNosyXxrIVHnR1mORpE3DPRyRt2rgcivLLegGOgrrRxPD1LheM0agt3Gc16cxXLkTUj4iAgpghTVsgCEOl+HNil+dN+OPDbzqTocxrPZtWJa6s3F3uERzmWrsREJAYhFvD7LhrhYObQTm3W62XRrbCI6KrZOJMebFX3l8WpQZuPjgOBON3QxYQlL48elxtHBUgZWB44YJp1GlIWDkX2w3bWM+s66cXWHUkbdh6OgQPCs7wR+U/CA/lwZGmh/zBwyCPrKvuwl1UkIrZHLzghqeLaTF2FnjuXyyajmo4N8hLxcMoT/ezq4edrsw5dqdiQUrHDdnZbu7VD2msy5QQeMLsXHHGsho9Out0/vr3YBwfmspp05VeoMLYd8fSVd/WaihBeMPAxx9CVrUAy462/e1k/vtB3+3Thgq4oKhrbjtRMIvI0ALPU6WAYkGbjU94njtUq8zge+dEQq8AgDuKR9QToJ1w01s1JjbqKQdThn6RjJ1R44lEV2NqQ3y+OleDIHv2lUQcYwiNrmw6NpoPMRxjVsRu7HtTYIBjuizTsJNUwiVzcNw7jxePJV6FwD0pz93RXHFAjxbrPY/ItobqxoW6OMKyWoj5MqcEvjgX8d3LPOLy6mCdPbBhjdi9zDxxaklk0psGpyIdxFKajWr6Wg2wIA2pxBfzH4QjBgblfHJMnIB6+teP++2xnHHWEg6ZHeH4gaqNxZ9jWPrywWorVtPdb8zDpg+AQ68HiEWX61093xPFM0jeohFkfX9io8FNHE6CsHwKDxsFDow7OyhYmu28ckbac+xgBXcKzHXFcBxyPqQpNi3RtM9xinxpDiI/dBx73bUljY4raIvYNXvbZPjjIkvLCgCo+TBGOq9HAIvmRFoVINvIHxOGMxxOfe+J03nZtydpVUsQx84ePdJzDVX7GRETDboTxEDi88bh68uSXYvEge6j1jjg091eccPgUOcrvWTRwSG2dmIk2CqbxEDhi4yFlFwtnUffCgcIhx3FwSlPHeYmSCUa1CUUh5YeHxfGVlCgtDgvti0PRiDC19rT2vkpTaNGLQiUoHgiHCTieSGMbnePuOCqqhGGXE4bg+Sx1FU6i6R7b2ZILfCYPgGMVXMuhOFA6FoqGwOnUW2j12citbrIXMY57DzsiW/oEbCkFC+t9cZQkHDCGRrNVjIPOOG8Wjbz1mIfAkQXXUrDxUPsqi8OBjhSSUt7qRzgARIdoFP0sYhoPgcP4tKVSe5lSwPD4MQpHzjvLa8JRrzv9arGBRaQp94vDpDgoSBqUtLRwVOWCxptnWsbeK6GxG4w8HW9ZrR7GtdCaCMwzrpe749ALJHCqtPKrEnj2bpAv6VKUe8axauDAMdTdU7inCGIGxkfRYeC1lTrgcOvZ8rAPisNy3jXIknY5WgjB9K9mdJZPlnDUu8FIzcZD4cjE0+IUan29Fw6Yt1d8nkfVXTi2aEnLbNw7jiwEHud8RHmQrnQ4Wnzzs8d8XMOPUuwgGZ00HgrHV3Qwqx6kKx3SgfNLMvkT+uLDnEmnEb1vPxtcC+Ogwvf1njigIEaz19FAzWDJ6KbRxjGd0v+OieMqrgAN0JVuHHrGU3K2gWMIjLx7qrrxgm9zzIVUcWuOwKSJA7R9iHD04JADTg0cQ2D00MiSwcjSF7jhXytuV9MjxmGUxOkhwtHAce0PA8oZ7ggHJSf5fjQy0RB440U8fAGHUrTKxyUSBx6UxA0Sjq7SMVZLeQlCGOBUQySjn4YhGFe5mYJ4NGeGQG/GlJEIxy+x3qEH0WjgOAs4VKor9SDRaMeiEY4pTLhpncObzuO5PmmD6MJMx8dR4L9x9tkeOJ6J6Zi1cKyH0MhNv66YgkaD6sIEHnU6z1+X+aiBB+A4B8W8GyYcXT1axqES0+Fw5AfQMEYFaSjRtdTtgW3cejyKiEQ4MA57ttwfB1pStW7gGECj/+xSEc5e1Mzjqq7i0eVgpWp9uF3NQtICOPRn++GwjKMZhA3DYXok45YXpPnTxRrs6hVWleJrfvxY0cEiEuH4O30Qjkoci1rHp0fKfYXDmEKnZ3HgjCC4XMM8/NHrWEQOAxLheDIWDhvtEHASvJ9wGFPC60GZcOFFfmXorNN0BTwYQuV/CeMHdXk1HQ3H0/1thz7hWWObjJbv52SdosAojC7y22bWgg63rLvPY+A5hPJ2OgqO+iAcjxMc1SE4TA4iYfpzNWPCOHnXoGp+EA6X0n7xBCo/Y+DQ8dEDvZ/p2ISCR0HNpNCdNPjf3ceIhHLYFxilH+Bo9QLGwtY2atzvj2NAnQPsS67DVHudhiLOit/uPeJx5XD80n2LswNx8NFtHWbMy7Xay80Omid3QNZaN09KeT/k7O5OZiQbCQf+MBaPadNVusYLzyAUO6crA4ennb+ZzMISucTn1oUL2orpHjQQhwsB6+u9cDyj7TYLwlH7VXfhNZZHwcE8FrnqPKVztTJ6uMLEk/rmyRdfwLzc9fPlvhktBqXWyqQk3/wn4qvV4FbCLiVSXF0xmSyciDRPhtZ6Oi31cBgZjGBnAQdE6XY0HE5Drswjc+UPKKoDaoI9D4SosIRADufEqlLVt9OizgfDoPUXAceTr3YIS3tw2LVfgnH1SB5IxPp5HIhjReKRAkEvU0xdaLIN",
    "A5ahTZbnBSxG8Y/aMWnplw7aO1V4GFN4CkzF2jzcWzhEV+Bbr+ITXLlv/2k9zSu95fvc/vP0qigbix9Jt7/aKWnpkw6mkXsQ9Dy6gkps3WE58sOEwz2tA21otrTJnYRu/vorfaV13X02sfpql6SlFweKaiEowss2uh2TkZrugSMCPUW9j3A4s+pikfJK1dtkw+iuI/k+8L+qhtd/OnGc8HoDoiH1b3n9cAxRTVgm8tz7tOG6Ascci6KERxWQ3Bn8FxriAUQWi0lZbLMbuupYT9A4Z322Dw5cJacWMxQOcHAoD7kqizzlod07cvIcv/SBOJy5+1eHAeM5QKJrTam/6cABRLamLLojI46qBhTv74ujwu49CkfO1pN2QORBY8Bkm+YrH2JJectCxjUPMqEmLzRNUuQdOCbbrHHRWSKQmEU+PAhHJBzKHxgqTczDNHgMsKQ+KDAmWXcDTG6x6aDzDhybeTQWejSWWMpqzMNw4D+Ri2eV+6i152E0bDfaDUcfjPDG0JXMmkJnskFmtI0jHAN3HxyMQ4N9M+j54Vg7tg/lx/nI6LIhHptxmABjQ5gOmwW02gVHkwanWToqRVO98RAcMA5VlWg1cTvGYsKphBbxeJTrSSoem/ysX6d3SwaUGnrOoUTde9o2Z1RTPmA9VL+jLprZHpzcVYriRAnlDpAOcKKLEqDmYOXgXBdHRfi9C88Dj3UNcyyGVwrWra0SMNFARVTDy/egVjhrYu6lkUffyTntWQ6+Of7qUmTmek8c4GixEWDQcuCOu7ClSmqXIDhQ1hviWJwUlen1C81d804Ab5EGCMOiLJtK2KsqzhvN3JN3WGB+fuIKytneYViJONCvOGs/iXFUYFGYR56GCWYDDuP39VTtxSu+BJhjSgs81DAcznDwZ57AE74i+nI88LSvZznDJXA55ZHoQILgsiKWXt0nMY7MbLCkAEQlNKI7a6KnzB0QYNcQuh4aZR3k6CT+irj8QwfADsGBoQa42TyoCmzJxDSpvhUeJhaPLUEYrMvTfm1rvPy8YQdxgWc+G4ADNLmtHI3VJlDvOD8sZ9Hrmk1HHoQD+iUTsLGV9lHzNhzNIhXwwIJB4fUldZLICtZ4lum37Y6/6laMMmltepHGgn6+t3RoXKqMEWkQjrLMEQqq0aotHoNCUuAB1aSrsB+HL3K6KqAdimtBHY9ssh1HMBwd5jwulf5dfUCttKKxY8IRbNqMPqLDDGbVFo/tuT1EFSXzsKH3S7Vh92d/e8Xrr3RmGt+1O3Er2/FrE4f0FfZsOxEOiFvQkpZ5y1SjeKRxN/51y5SaVQ+PCt57ajZ8ye2KkiUJ8DZUTQpQlRNfGOH6pBz4j5twGGE/3xsHvU7C4V+Urz/ggeJVLB64eHZQ4cdkZFCvgrrQFN6j8FyhgcGAbLKpTACqQr41j4ujskcsHv6BrtPeOPjHhjFp2TDWC16QmTfFY2AZjHjoCqRBt2WDHoXVFGNWG77XtHQBIYUacHJzRqu1XfxfonNiHNn/4jnKwR3rXhzgTs0sja/MGs0KpP4N8RhcFcQIxL3kK68YDRjOhrgIpYxZdwmH+xQUjhmZ+Ins13ZqlgMQLxyoK0MN6WAcmFKUsl44NaY71UgNAXG+BN75Xx51PFfOD99G37zTydYzEI4Z+1qTbA7OOcyXMcrBhrQPBwVbJqiK0GBYxTZt2dZvy7Gb9ajzeen+tgw4+iIwoMFv24Tl61x/nvF5hSd4A/zz5eHSsYpwwD9XyGrQeru2mC0NSPgRFrA1UBXnV/wY38+Bz/DfuzMgdTbT4ZjNvCEtZTV/ZPfRkGKAfhiOCk3pKpWOTPMeLB3qHr04BvZkb6FnVsJ7wTQ/aWKw5e3J3aDsgOKhda2jyYciD1UpQ5M/lR5OoyNIJ/OAheJYOko4Xqwk0b/drC2Du+1Rm4WnxRJH1PdlHJ+rZp2UfG3mA3QcsT07BAdP3WAknkW6oqWwO2Na9A7MIW37vc9nUPJWtpaT0iQiVawMRaS7GNLunAX3omIfKOAoILmiTFpLWXnapy0HvdUBNAlHqbv21vLUBQboX+zmZbtrpXhTl46kg4VjFhXcBuGY7nyOyQyjiThm7QKbDkvk9Hc42bFDutJbOtYSWjirBK6LcJShDkTpP73bjUd5duNhBtthwOGsaJEuCa//56Orc7nztrZf4dqwXQxpA8dzbErSuY1bmTEgIKHgP4Pm7XSAdEx342GGmx3CkeMdHaFYXlHu87ensgGvqHfVlQYOBEGHnAqeMaCgNAu6Ap7FBH/Qg2O6avnNsWB4Uxq2gVNIFOL86PKWnXSlgYPOb6wraUkan60GHLoW4RiGYwiPTe2obhw51UdNmNDVcVoMgyF06Ov5/jg+w061ons8TNCWJg6zHUccU4ztZ7EnKgVj2ZleNGj8+Mknb+7u9LMDcOAu23qGaxkq0RaS4oCDK2UPiAOC9NBZccH91dVfHjVovPgE3tDFxdPlYThcwEc4RFvoKXfBYRqTPWPTmKadXGPiDBAiJPWHT5Z7PVlrylZf0mWeVR5rS+gxaHCzq3iCqScqnR5PW0q9bpaN8/zU5YFwdlu5XG5PGikOmoW6xKMbjjGJx0TEg+uDmmrpm3BkqyOLh9KtFktmJjSmhpXb8XCcXeIiOScEVygeHKj7ngvs2LudbpSOY4uHdJxMX8tpFOl4jh3rs3/jq2ka4pEHbak0+ZZVH45sdVQe0LnP0WgcFQdGYZeXcolTncfi4bsLM+GxoRy2Oq5zuSIcWTJyEzVZXo6B4zP04F9f+jsS6U1ns0nazYHSR7EZhzmueHALDrPLiIf/4KflKDigSv6KcUBOVJC6/Ku8SVEXrWs+xrilWHosbaEeHE+atRvXfx0DB51meRWkw1tTuXLGLFhdNJxA2oTDNHiM7VrYlkrVuIHjkzFwkGN5dRkugKPMBXgYqdnjwBEsvzabG0+N+t+xbKnBRmRjfjsbD8fr+SWfKK59Yrsy+YwmtwzO9sHcnF4NxHEUHqYm49G8q3JEHFjt0PO5ov29clEVD2LngUcVDREOaUsex3joLhwEZBwcuMt2/oruB/QDSvzDzXKYaMRpQv7z4V3aI+AoIMfPsvYNt6PhwGOS6tUccEQrBHIfgMoHOd5Cs006GjxGTuKuaq1IXDvEYxQcz2D+5pKkgxSF5MNMk4fKNdt7+EddI0dj8T2zFNkYOJ6DJdWvl1/TfU6wLpnqTGWLRnpGOsv2PV+9NwyHw+XxfetTRpEOrAzq+fJSlv5ouY8k72Ux3YQjO6ZweG3p/EGMgOMznBqdz89EOsJBWrPBV94vDnwR9GqSW7TGx4Gm4wz8rFx6LMesKbWddoutuU9tmUY4NmjLCDgwu3emg3BA8sJFIHiKpLHu57Bx9uA+xYOqCnwmrY5vFRsdB16BNl/O6fL4qpaaGN7hFfbOGJinuKVXhcd5j4bDdPf7fRoEkdjRcGD+5nTlki8K1P6eOx3Pkhpa8iQ92slGHAdpS775nOkU8pai/U/CLy8PxvEcZxlIV8Bo1FgSExxhwCWHoRKX39+ScEzMkbRlWpgtNOBEb48xfbk8GAe72TksdtF484bHgSFqSS9J4ZSjRKUulTmStuRbhQO1pfuf/cPBOOiSqzkGYYBj7XHI1ERJPzQ4IwmTbjgeZHI1PY62dJ6sbuBwsXM+blAqOMivXIrpQOFQsO9Ga797psRCA56xWDl9wYm2UodO3Zg4cr1tesr5+OPh+Kz2ugI49Jpx2CAdlOw791Y4m+9MiAHh0C6jOYbx0OVWX4tWvTMwNYfiIEN6xm6WLiJh6UiO9+cYDFL5BQ7iaPAxRzAeRnAY2UyCyWsUl66mMMvYEadPRsCBrXuIwS4Rh6at4NabDrl2VasrhVbU/WQKMymxs30EHLfkydI6eeaRUCqdw+VCXdLx04E4nuPBjdLriuXrzeODWrWsvqlQTUrwtzUdIRw/Tr91uthRI5e58xW6eAiHOnHsT4Nx4CDD5Xz5Dnfradr7",
    "vA57q+CE3Ex2iOFQaelnbswRxAPmWfg8bD5TSjVOeaH65HjPyBFwPKcjcK9EV9a8FdzvUMMBOuy+UXMO4g9/Me8xcMCU9UK2ANESn+YJ0ZyWOpjmeZrJATEp4aDu26XoCglHdFcgnlmbpThKWaMJ8froJbHpLQ20zHhuVtPg4ol/6BxrpXPTPl60fxCGOFg45iwcloWD+7R8X16MA95jWM9YTDeJx94xOr5/7GDIQaYWjXXdmeJ/chiOpyIcr5AD29E1Xbpa8301OuAgzxJ2aG7EYQ7hcTKZzdhszGYqgoHdDbiUrSthOQzHZ9eJcKxZOPhWb63pfCdMdzACWGuShU0ZEJwdAQeeaU4OkwcadD3DQncWPL5ZHoLjM9qNLpYDcShvOmgiu0LpmCjyujmuwQ9D4FdHMB7oXopZjAM+wt/NUHfyBYwAjRqSAg5SFYg5zojGbB1ZUq3k+sRyQdoC49nG+M2RVPtYHacEZPKWcOARFnQ0eXdx8KfDcJCqvJvPX7NszMTP0n2jsn9Kk2WDDG6V5XLhJhhaNd0kHgdWxMLOgRP8H+lJDq+lzNNe0+GG1OG4a6jK7xV/gLeAKZl4R22ZnMxmJ4sVnA7mP5Lz6cfBgUmzX8EAwuFEo5yRac3TaAOHlA4LOgDHxV2NudvZ2kLi9vr3a+aBt0iGu99hVg+l1cBOfNwENKND+dCmWx2jIMZFLxN0ZRbFpyagiLKagwwpeJaLuzv0KpDOr89enYmugH9VIRbDQAg1mdfA0wFWzW2pI1SAQhXQCI+e7SkBx2GGFOOOi++X869xQ+lazefiZy3eeBxfYw1z2IuFyekAKQ92gjveaDzMwTRA9kyysqRzqAOB/OFwHMvl/B3ta9WvJfaAmLSu1umt3mDEfF6nozHC6RG0JSkDNoZ7sj4chwoH4phTImtr7sFxTErl4+YlO5Ll6jBlij3+sbOWJo6+1RjxxODkpxFwzH/NNPTcCwdYUu0j9QaQGAeubMg3actoODpmOdilHD4TFnAADVCU2qlKEA4nFbYLR9WUDviMcpO2mMNxyPHzjn8kqYO8PBzHK6JRwcxgEA6HA/P8BIf2v0Q4cplBvhccq004DheOZfaa9xpD+eeV8jg0VQgTHIkd0WHfC50jHFNbGvNG0/CNWjSyMYVjmSlraZ3g69hyrGsSjhiH7sSxKKNzhEfCEZ2vNf2qMoJwLLN/vKOuwdkrH6dz+ThIB9mLFEe8fK9xMmpUHNFQTXu8ZmTLgVHpG6y/vVvGwqHp5mbCURMO33VJceRQvzMbjKk5RDZk5ge8ymYcYwgHRqVvKIl7F2gobWMctEE+uaEkOn3lz+QfAQedKI2Hj8wxhQPDsIs3+izUO0g64gphTZdx2MSQqElLW1YjaYuQWEhib0w0fXRM4aAg/eKNo/F6DSkKXFODBVMV4cBQXa+VDtrCOAxtsOBD+ePgmEb9Jsnbon3YPeLxcjwcmLcowmGxeR/EBDJ5GotK3czM44AdBXTqdnUojqlZgUxEmetJ1IIzKDBxbBoJxzfLMXFghg84IBgtAg9cm0b9SX/KBZclEg4sV/kdhdN9LvCZGh5tCUJBZdHEMpxEZVPTgWMc4Qg4pMqhXZp/jvKh5JZNxOFMhz/lAm8/5x3mspgx31c8YMK9mHS89whI4/dtHCMJh+BgJ+siMicjxSld+q64CkRlD4+DdmVEOML22+keq4BoRR4eG+rjcdKBY5LgGEk4BAc5WbhLwBkPhwNEo1BxFUgLDmrma9lwD1fuzDSvv+3hsVFbjF8ZuMbFxbOZXKo+E0Rx+81vrD2GcDAOdrL43u369BRF41RwUFwWK0vNOKTWrSt/tnaPyMPkhdLxU9e+GVlC1TyiQUSaumI+GRPH/GspnoOdUIjD/R81sGlsDnEoPycWcEwNrzFlddlrNxKI1cpcXd2GS06KwjNSvjEp8rJIcWTfjIsjVIvBr5wiiAJ/hf4CTQKBPfGDYhyj4wUDYj14y8lqv2taOv8YziKCtMDaOFqyzn2F9OjbWJaDi4OXQkNwFO63BMXy3Jyt1nh9sdwQyjjQXLBz8fuiduax4XAY3ocitwRoWYI1MfFRr9EsB+OIerLug3PEASpjKdXHvm3FV7ISDgpKM3r7uPUXt1Nd9ZnTQScRNoSpoD63mfulpGtck2L6eMKBtdJL33WrKoU4zgkK4tBcB1qHu74lRudzLmGNei+PnXFMO2+6gYPeZFHykQY6OnAoURUczHdacnoKwoEqs6bm3JokZe232c0iHCbcwbAfjwaM3pNmNOoD5iSeZHg5Kg6e+ZEmNOFQzoCAjNA4UPhV7hqjoHQV4aBdhDje0MXjoOJP42iVSRtPI9IAHIr6CBhhucQE5OIUaDgZaT1Wlt9HOOiKopMJXxvQzWNr0WPaPWrdIR4Skh5BOByO1/4mXjrFgjjO8b9RsTDgiCqlfh0SRUplHZ11MQdm+d3nzZrjCyMLxzKTo4A01mLXhOP0/Bz8rc9sbehGSTtfHAtW+6kwQXMOdWe4Ps7BuBBtHEU4ltk78rE8t2DXZDuc8QAsHoe20cAYtOIW3pKuPA7PQ5mO+GOUU5KtWx3MqDSW2aX3sVQCJRzna8RRsHxYLTz4zt7S4yCVlgFYzWdNO3gcKB5TukOzudzm70fGoXiUg7WAwjDnYxVJCY/N0SEGqhbiLHgiHV5bcBEOfp+rNo+B79qEu8/MKlwT5tstCY+RhQNxxDU/TFYopT0/FXWxWAfh+EPjYMNCHIuo9ITTb1kfnu/Fgzcsu1AL71b0t2TJWY5mvfib8XFEw9Z1jAOdLdGAw4IyZUmliQU7Fu8AQ5+BebSrp8OODU8z+iba34RF8kG1wxTHy5FpOBxhhIPqgIDjHMthpxKZWkvnwdaY1WIZwpBjiSx+i0e5ajqYYWfKJSUMp6y49DFr0sjGprHMnlHvQOQD3jGZDjIe5xaFAzwx46ADgws0HbEDNNFFPxzEmAYPMwjHKvomdTRmoxr3Nh1BOJbZ0+vkTrI1YnAOxbK2EA0IvyxXUMGYwnGT+CpQE3ic0I8WN4znDR7DQlMziZagex6zFg0zOg0Xlb5JLmmD91yA6bCoLe5DK9JRMQ7sQSmTXgUaiceJH+Z3BiRt3pphgbqIGU0YY/Vnll4Ug883x8BxcVdFtpRxOIcKxeNT5bJ8bEVRV5IeOrbQxmF8oXem5eoKvROP1qzxZBKuQz5Sa6XVsr7z7ZOa3jLhgHjdBSE4YYnOWHttwRyuXYsIA7EzHToQCY/VzjySqOuodlRa1sBDf/5CiwScwzIkaCc4kwpFIIvNe2zEibbU5UYcyIPPQ0HIHjqrQ4fRm9f/hlIg+5e/HguH46E/f3tzc41GgRtONCmn1ufnEpxrqqaTeNR60kiu/NFGPlmg2ZySwmy6i2cgk+R6tKOoivRZ/uHFjfv1c6wOMg4+TMv9BVleQTxscmVNdADYRA1EqjPTyrV40nLnQwtdcpKZo9BIlux9SfZSei6WTj4VRThUy+pi6+SOFtEWg97lJPAIt78VB/DAekoTxzfHx/EbcR8BB0ZlaEFRNizywBQ4uv8rlCKcfEQNRCXrDCpWmL1T29a9yMdRlca+UsvVUsKhGQdk+Q6HRRo0NNYjHhh8JDz4sDqUHfMDeJgGjiOpSnPXcdCWOEtBHLS9AtM3alU2xUPumpo05KP2B5P9AeTDxMN9g7/eB47lb+ogHrLEQx7BgSUz2yUe4jpOIh6ljhca3E6H3sCySTyOpyrNOxasFAixJqRV9Ky1321SUxLDF0D55MvPoDR5hJPrhdmXR7IR/Wg0GjjOpAREHSYbSYeKF99oGlXWcVIbIosmD389Md6Csx+PuAj28p5wkLawS4EDLSrFEZUgcHuUVrR1pjHiGOMAHrWMQVC4sheP7KiJbA+Oz66lb03NhhiH1cnl05jkUkLSxGFSHlontxJrs9qDRxSS/t9v7wsHLYiqtZ/2iHH4y0g18+CRn1VrIDhVlxzHEeLrZ+kz",
    "98Tx8n8s7w0HHMiv2MXqKjWmcr/mgi9k05YuHmhri0nmuU5mOr3ADe7f3ZVHEI7/s7w/HM56CA8Uh1g8xGwsaJEEl6mKadvVmi08wMWY3XgE4fiv94kDxQPFgiavg6OVGwtLvhzOF7ymTd+y2sqjpkt0h8enPu7Ifn9xnzjgZoGKOehIPMKsC+Ggi4txOVLeFA9++Sd9PKiuXO4iIN50/Pej0ujA8RuZ9CDjGXCsYxzO3+EUGxaI2zhWZtIvHxSnVrsIiL+d+s3yfnG4WMxPvvgMV/lZl4Ajo7G+jtt6RbxPOuVDRjEhKMsHCoi0tcx/ubhvHGA+mAeKRzi/QNqi/a3zYCLoNu1/TsSDfuCLFAfyqGIBQbbZoCs1ZcjlhyPT6MLBwRgcftNRxi/aoqONZjyHfZvfehzh7TVwTFL7IYWyYrvGhF0Mx6bRiQN41OGoqA6HW/Cd8JScNCKT92Kieobp41FF4iEas4FI6Eq8eRgcXl+kFZVoS8k4VlzEzFqvnT9enLR5VCwYSdiem14icUvzd0en0YPD6wsn9Kl4BAa8LbL58n3s1OZReflIwpBCVqGFyyWbt0ncB40+HJ4HZaM2EQ8a7lgFIFlDPELw1CUfTRZYGdJlbjYtPjU/vFkuHw7H8o/X0qeUnI7Fw732xSSLWpKps0yk3pycbLKn8cXLusbr/nqOjy3OLpYPimP59lqEmmfG/ORgPTOTidngBsLfTU667UcSoMbzJWXeYuLim7OL+6GxAcfy5kffF/DuRdFFA5G2dDqCVa+6kHxU7Tu5fSnl4uLid2c//MB96vyHH353cV8wNuJY3ry4jq7N5jYDlkvBemwSj+h3MYmu+CN5QD7orV/4Z3mfT7bxb28+F7dYSeV0LTPY2QbxiH63AAxpwJ7LIEtdhw2g/lTZ/b7/nXCAgKBzQUGWBi3Yks3ikVQqaKQwrZ/6UD0SDCoxv9c4QEDEgggPfNmqXzyaWUi0FS70syWPi7oOfEjg/cbhBOTOv3LtG9agLv3aYtLSTVM6pL8fFIVxvP/SQQLiecCuAs2Z3EBtaeX6wcF4Gt7r1u8/DhSQeC6ZdnqaDca0Xejs4KFTF0uW9QPAwRZE1tdiy8l5l6xfPNqF35Z8nOQy8FDFXveDwIEuxv8caQsQbC7tEw+z2qouEqH6TIDV8YPA4QXEv24Y2egfYGpVwk+6eORleodDVX8wOBIXIyvje8WjBeikk0cSon5Q0gFArutIONx/VN9p4DanTvGgtdZJvP4B4Vje/CfpCrAvUMPvzuzhcfI3fz7T8fD5B4TDu9y6xvuvtFbmQB5/84vlL377+oxGz91z9iHhAIWRRv5VXsB7GD74NummAc9vf/vbf7+8vPzhf7/69w8LB8aoFRV8YVnAbb7DgFcfjej58weGwylMJRf37jzwtpXGAz974HA80PbdXXy3K4+Xk/ebxl44ljdQR727WO7K4+Wnfz95r2nshwMM6h3o+MV3Zofn5afLmMd7SGNfHMubf6KS5n/+dIfHfcGnn/72F/Isfz44fqbPRxwfcXzE8RHHRxwfcXzE8RHHfT3/D88qM3leYhMvAAAAAElFTkSuQmCC"
)

// Occhio (mostra) e occhio sbarrato (nascondi).
class Eye(private val crossed: Boolean) : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    override fun draw(canvas: android.graphics.Canvas) {
        val u = minOf(bounds.width(), bounds.height()) / 24f
        canvas.save()
        canvas.translate(bounds.exactCenterX() - 12 * u, bounds.exactCenterY() - 12 * u)
        paint.style = android.graphics.Paint.Style.STROKE
        paint.strokeWidth = 1.7f * u
        val path = android.graphics.Path()
        path.moveTo(3 * u, 12 * u)
        path.quadTo(12 * u, 3 * u, 21 * u, 12 * u)
        path.quadTo(12 * u, 21 * u, 3 * u, 12 * u)
        canvas.drawPath(path, paint)
        if (crossed) canvas.drawLine(5 * u, 4 * u, 19 * u, 20 * u, paint)
        paint.style = android.graphics.Paint.Style.FILL
        canvas.drawCircle(12 * u, 12 * u, 3 * u, paint)
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

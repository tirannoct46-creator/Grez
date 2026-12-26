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

    private fun ask(heading: String, fields: List<String>, done: (List<String>) -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val inputs = fields.map { f -> EditText(this).apply {
            hint = f; setSingleLine()
            if (f == "password") inputType = 129
            box.addView(this)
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
    private fun login() = ask("Nuova playlist Xtream", listOf("nome", "server", "utente", "password")) {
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

// Intro animata di 15 secondi, disegnata su una tela 800 x 360. Un tocco (o OK) la salta.
class Intro(context: android.content.Context, private val done: (View) -> Unit) : View(context) {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val logo = android.graphics.BitmapFactory.decodeResource(resources, R.drawable.logo)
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

    private fun box(c: android.graphics.Canvas, l: Float, t: Float, r: Float, b: Float, color: Int, round: Float = 0f) {
        p.color = color; c.drawRoundRect(l, t, r, b, round, round, p)
    }
    private fun dot(c: android.graphics.Canvas, x: Float, y: Float, r: Float, color: Int) {
        p.color = color; c.drawCircle(x, y, r, p)
    }
    private fun line(c: android.graphics.Canvas, color: Int, width: Float, vararg v: Float) {
        p.color = color; p.strokeWidth = width; p.strokeCap = android.graphics.Paint.Cap.ROUND
        var i = 0
        while (i + 3 < v.size) { c.drawLine(v[i], v[i + 1], v[i + 2], v[i + 3], p); i += 2 }
    }
    private fun shape(c: android.graphics.Canvas, color: Int, vararg v: Float) {
        val path = android.graphics.Path()
        path.moveTo(v[0], v[1])
        for (i in 2 until v.size step 2) path.lineTo(v[i], v[i + 1])
        path.close(); p.color = color; c.drawPath(path, p)
    }

    override fun onDraw(c: android.graphics.Canvas) {
        if (start == 0L) start = android.os.SystemClock.uptimeMillis()
        val t = (android.os.SystemClock.uptimeMillis() - start) / 1000f
        c.drawColor(Color.BLACK)
        val s = minOf(width / 800f, height / 360f)
        c.save(); c.translate((width - 800 * s) / 2, (height - 360 * s) / 2); c.scale(s, s)
        c.clipRect(0f, 0f, 800f, 360f)
        scene(c, t)
        if (t > 11.5f) {
            val a = minOf(1f, (t - 11.5f) / 1.5f)
            box(c, 0f, 0f, 800f, 360f, Color.argb((a * 210).toInt(), 0, 0, 0))
            val size = 200f + 100f * a
            p.color = Color.WHITE; p.alpha = (a * 255).toInt()
            val h = size * logo.height / logo.width
            c.drawBitmap(logo, null, android.graphics.RectF(400 - size / 2, 180 - h / 2, 400 + size / 2, 180 + h / 2), p)
            p.alpha = 255
        }
        c.restore()
        if (!finished) postInvalidateOnAnimation()
    }

    private fun scene(c: android.graphics.Canvas, t: Float) {
        box(c, 0f, 0f, 800f, 360f, 0xFF1B1040.toInt())
        dot(c, 660f, 80f, 45f, 0xFFEC4899.toInt())
        for (i in 0..11) {
            val x = 900f - (t * 40 + i * 90) % 1080
            box(c, x, 130f + (i * 47) % 100, x + 70, 300f, 0xFF2E1065.toInt())
            box(c, x + 15, 250f, x + 25, 262f, 0xFF22D3EE.toInt())
        }
        box(c, 0f, 300f, 800f, 360f, 0xFF120A28.toInt())
        // Cammina fino al centro, poi si ferma.
        val walking = t < 8f
        val x = -80f + 480f * minOf(1f, t / 8f)
        val swing = if (walking) kotlin.math.sin(t * 6) else 0.15f
        val bob = if (walking) kotlin.math.abs(kotlin.math.cos(t * 6)) * 5 else 0f
        c.save(); c.translate(x, 310f - bob)
        for (side in listOf(-1f, 1f)) {
            val foot = side * swing * 38
            line(c, 0xFF312E81.toInt(), 22f, 0f, -90f, foot / 2, -48f, foot, -8f)
            line(c, Color.WHITE, 14f, foot, -5f, foot + 18, -5f)
        }
        line(c, 0xFF6D28D9.toInt(), 16f, -18f, -165f, -30f - swing * 25, -105f)
        box(c, -32f, -185f, 32f, -82f, 0xFF7C3AED.toInt(), 20f)
        box(c, -32f, -125f, 32f, -112f, 0xFF22D3EE.toInt())
        line(c, 0xFF8B5CF6.toInt(), 16f, 18f, -165f, 30f + swing * 25, -105f)
        line(c, 0xFFEC4899.toInt(), 4f, -8f, -178f, -10f, -145f)
        line(c, 0xFFEC4899.toInt(), 4f, 10f, -178f, 12f, -145f)
        // Testa con capelli lunghi dietro e occhi semichiusi.
        val hair = 0xFF231A2E.toInt()
        box(c, -38f, -250f, 4f, -175f, hair, 20f)
        dot(c, 4f, -218f, 34f, 0xFFF2B28C.toInt())
        shape(c, hair, -32f, -225f, -26f, -258f, 8f, -272f, 40f, -250f, 46f, -232f, 12f, -244f, -12f, -232f)
        for (e in listOf(6f, 26f)) {
            line(c, hair, 4f, e - 7, -222f, e + 7, -222f)
            dot(c, e, -218f, 2.5f, hair)
        }
        line(c, 0xFFB86B5A.toInt(), 3f, 10f, -198f, 24f, -200f)
        dot(c, -12f, -208f, 5f, 0xFF22D3EE.toInt())
        // Gli occhiali da sole si abbassano quando si ferma.
        val drop = 18f * ((t - 8.3f) / 1.2f).coerceIn(0f, 1f)
        c.save(); c.translate(0f, drop)
        for (e in listOf(6f, 26f)) {
            box(c, e - 9, -227f, e + 9, -212f, 0xFF050505.toInt(), 5f)
            line(c, 0xFF22D3EE.toInt(), 2f, e - 5, -223f, e - 1, -223f)
        }
        line(c, 0xFF050505.toInt(), 3f, 15f, -223f, 17f, -223f, -3f, -223f, -26f, -220f)
        c.restore()
        c.restore()
    }
}

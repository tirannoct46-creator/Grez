package it.lettore

import android.app.*
import android.content.Intent
import android.os.*
import android.widget.Toast
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class Recorder : Service() {
    companion object {
        @Volatile var active = false
        @Volatile var stop = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("rec", "Registrazione", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "rec")
        } else Notification.Builder(this)
        startForeground(1, builder.setContentTitle("HYPER TV sta registrando")
            .setSmallIcon(android.R.drawable.presence_video_online).build())
        val url = intent?.getStringExtra("url")
        if (url == null || active) return START_NOT_STICKY
        val name = (intent.getStringExtra("name") ?: "Evento").replace(Regex("[^\\p{L}\\p{N} ]"), "").take(40)
        val end = SystemClock.elapsedRealtime() + intent.getIntExtra("minutes", 60) * 60000L
        active = true; stop = false
        thread {
            val lock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hypertv:rec")
            lock.acquire(4 * 3600000L)
            val file = File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "$name ${System.currentTimeMillis() / 1000}.ts")
            runCatching { file.outputStream().use { record(url, it, end) } }
            val ok = file.length() > 0
            if (!ok) file.delete()
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(applicationContext,
                    if (ok) "Registrazione salvata" else "Registrazione non riuscita", Toast.LENGTH_LONG).show()
                active = false
                stopForeground(true); stopSelf()
            }
            if (lock.isHeld) lock.release()
        }
        return START_NOT_STICKY
    }

    private fun running(end: Long) = !stop && SystemClock.elapsedRealtime() < end

    private fun connect(url: URL) = (url.openConnection() as HttpURLConnection).apply {
        connectTimeout = 15000; readTimeout = 20000
        if (responseCode !in 200..299) throw java.io.IOException("HTTP $responseCode")
    }

    private fun copy(url: URL, out: OutputStream, end: Long) {
        connect(url).inputStream.use { input ->
            val buffer = ByteArray(65536)
            while (running(end)) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
        }
    }

    private fun record(address: String, out: OutputStream, end: Long) {
        if (address.substringBefore('?').endsWith(".m3u8")) { recordHls(URL(address), out, end); return }
        var errors = 0
        while (running(end) && errors < 5) {
            runCatching { copy(URL(address), out, end) }.onSuccess { errors = 0 }.onFailure { errors++ }
            if (running(end)) Thread.sleep(2000)
        }
    }

    private fun recordHls(start: URL, out: OutputStream, end: Long) {
        var address = start
        val seen = LinkedHashSet<String>()
        var errors = 0
        while (running(end) && errors < 5) {
            var finished = false
            runCatching {
                val c = connect(address)
                val lines = c.inputStream.bufferedReader().use { it.readLines() }
                val base = c.url
                // I flussi protetti non vengono registrati.
                if (lines.any { it.startsWith("#EXT-X-KEY") && "METHOD=NONE" !in it }) {
                    stop = true; return
                }
                val variants = lines.indices.filter { lines[it].startsWith("#EXT-X-STREAM-INF") }
                if (variants.isNotEmpty()) {
                    val best = variants.maxByOrNull {
                        Regex("[:,]BANDWIDTH=(\\d+)").find(lines[it])?.groupValues?.get(1)?.toLong() ?: 0L
                    }!!
                    address = URL(base, lines[best + 1])
                } else {
                    val map = lines.firstOrNull { it.startsWith("#EXT-X-MAP") }?.substringAfter("URI=\"")?.substringBefore('"')
                    if (map != null && seen.add(map)) copy(URL(base, map), out, end)
                    for (line in lines.filter { it.isNotBlank() && !it.startsWith("#") }) {
                        if (running(end) && seen.add(line)) copy(URL(base, line), out, end)
                    }
                    finished = "#EXT-X-ENDLIST" in lines
                    while (seen.size > 500) seen.remove(seen.first())
                    if (!finished) Thread.sleep(3000)
                }
            }.onSuccess { errors = 0 }.onFailure { errors++; Thread.sleep(2000) }
            if (finished) break
        }
    }
}

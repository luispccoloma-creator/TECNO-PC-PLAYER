package com.tecnopc.media

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

class MainActivity : Activity() {
    private lateinit var vlc: LibVLC
    private lateinit var player: MediaPlayer
    private lateinit var list: LinearLayout
    private lateinit var title: TextView
    private lateinit var play: Button
    private lateinit var musicTab: Button
    private lateinit var videoTab: Button
    private lateinit var video: VLCVideoLayout

    private val entries = mutableListOf<Pair<String, Uri>>()
    private var index = -1
    private var showingVideos = false
    private var attached = false
    private var current: Pair<String, Uri>? = null
    private var currentIsVideo = false
    private var file: ParcelFileDescriptor? = null

    private val green = Color.rgb(57, 255, 75)
    private val dark = Color.rgb(15, 35, 23)

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        vlc = LibVLC(this, arrayListOf("--no-drop-late-frames", "--no-skip-frames"))
        player = MediaPlayer(vlc)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = HackerBackground()
            // Deja libre la zona de la camara y de los botones del telefono
            setOnApplyWindowInsetsListener { v, i ->
                @Suppress("DEPRECATION")
                v.setPadding(dp(12), i.systemWindowInsetTop + dp(8), dp(12), i.systemWindowInsetBottom + dp(8))
                i
            }
        }
        setContentView(root)

        // Logo y titulo
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER }
        header.addView(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher) },
            LinearLayout.LayoutParams(dp(52), dp(52)).apply { rightMargin = dp(10) })
        header.addView(label("TecnoPC Media", 24f).apply { setTypeface(null, Typeface.BOLD) })
        root.addView(header)

        video = VLCVideoLayout(this)
        video.visibility = View.GONE
        root.addView(video, LinearLayout.LayoutParams(-1, dp(230)))

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this)
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        title = label("Selecciona una canción o vídeo", 15f).apply {
            maxLines = 2
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(title)

        val controls = LinearLayout(this)
        root.addView(controls)
        button(controls, "⏮ Anterior") { move(-1) }
        play = button(controls, "▶ Play") { togglePlay() }
        button(controls, "Siguiente ⏭") { move(1) }

        val extra = LinearLayout(this)
        root.addView(extra)
        button(extra, "📂 Abrir archivo") { openFile() }
        button(extra, "↻ Actualizar") {
            startActivity(Intent(Intent.ACTION_VIEW,
                Uri.parse("https://github.com/luispccoloma-creator/TECNO-PC-PLAYER/releases/latest")))
        }

        // Pestanas en la parte de abajo
        val tabs = LinearLayout(this)
        root.addView(tabs)
        musicTab = button(tabs, "♫ Música") { load(false) }
        videoTab = button(tabs, "🎬 Vídeos") { load(true) }

        player.setEventListener { e ->
            val type = e.type
            runOnUiThread {
                when (type) {
                    MediaPlayer.Event.Playing -> {
                        play.text = "Ⅱ Pausa"
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                    MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> {
                        play.text = "▶ Play"
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                    MediaPlayer.Event.EndReached -> move(1)
                    MediaPlayer.Event.EncounteredError ->
                        toast("No se pudo reproducir este archivo")
                }
            }
        }

        load(false)
        requestMedia()
    }

    private fun label(s: String, size: Float) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(green)
        gravity = Gravity.CENTER
    }

    private fun box(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(10).toFloat()
        setStroke(dp(1), green)
    }

    private fun button(parent: LinearLayout, s: String, action: () -> Unit): Button {
        val b = Button(this).apply {
            text = s
            textSize = 14f
            isAllCaps = false
            setTextColor(green)
            background = box(dark)
            minHeight = 0
            minimumHeight = 0
            setPadding(0, 0, 0, 0)
            setOnClickListener { action() }
        }
        parent.addView(b, LinearLayout.LayoutParams(0, dp(52), 1f).apply {
            setMargins(dp(3), dp(3), dp(3), dp(3))
        })
        return b
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun requestMedia() {
        val needed = if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_VIDEO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 7)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 7) load(showingVideos)
    }

    private fun load(videos: Boolean) {
        showingVideos = videos
        musicTab.background = box(if (videos) dark else Color.rgb(25, 95, 40))
        videoTab.background = box(if (videos) Color.rgb(25, 95, 40) else dark)
        entries.clear()
        list.removeAllViews()
        index = -1

        val base = if (videos) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        try {
            contentResolver.query(base,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                null, null, MediaStore.MediaColumns.DATE_ADDED + " DESC")?.use { c ->
                while (c.moveToNext()) {
                    val uri = Uri.withAppendedPath(base, c.getLong(0).toString())
                    entries.add((c.getString(1) ?: "Sin título") to uri)
                }
            }
        } catch (e: SecurityException) {
            toast("Concede permiso para acceder a tus archivos")
        }

        if (entries.isEmpty()) {
            list.addView(label("No hay archivos para mostrar.\nRevisa los permisos de la app.", 15f))
        }
        entries.forEachIndexed { i, e ->
            val row = TextView(this).apply {
                text = (if (videos) "🎬  " else "♫  ") + e.first
                setTextColor(Color.WHITE)
                textSize = 15f
                setPadding(dp(12), dp(14), dp(12), dp(14))
                setOnClickListener { index = i; start(e, videos) }
            }
            list.addView(row)
        }
        index = entries.indexOfFirst { it.second == current?.second }
    }

    private fun start(item: Pair<String, Uri>, isVideo: Boolean) {
        try {
            player.stop()
            if (attached) { player.detachViews(); attached = false }
            file?.close()
            file = contentResolver.openFileDescriptor(item.second, "r")
            val descriptor = file?.fileDescriptor ?: return toast("No se pudo abrir el archivo")

            current = item
            currentIsVideo = isVideo
            title.text = item.first
            video.visibility = if (isVideo) View.VISIBLE else View.GONE
            if (isVideo) {
                player.attachViews(video, null, false, false)
                attached = true
            }
            val media = Media(vlc, descriptor)
            player.media = media
            media.release()
            player.play()
        } catch (e: Exception) {
            toast("No se pudo abrir el archivo")
        }
    }

    private fun togglePlay() {
        val item = current
        when {
            item == null -> move(1)
            player.isPlaying -> player.pause()
            player.length > 0 && player.time < player.length -> player.play()
            else -> start(item, currentIsVideo)
        }
    }

    private fun move(delta: Int) {
        if (entries.isEmpty()) return
        index = if (index < 0) 0 else (index + delta + entries.size) % entries.size
        start(entries[index], showingVideos)
    }

    private fun openFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, 8)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != 8 || resultCode != RESULT_OK || uri == null) return
        var name = "Archivo"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0) ?: name
        }
        index = -1
        val isAudio = contentResolver.getType(uri)?.startsWith("audio") == true
        video.post { start(name to uri, !isAudio) }
    }

    override fun onStop() {
        if (currentIsVideo && player.isPlaying) player.pause()
        super.onStop()
    }

    override fun onDestroy() {
        player.setEventListener(null)
        player.stop()
        if (attached) player.detachViews()
        player.release()
        vlc.release()
        file?.close()
        super.onDestroy()
    }

    // Fondo "hacker": degradado verde oscuro con codigo 0 y 1
    private class HackerBackground : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            paint.alpha = 255
            paint.shader = LinearGradient(0f, 0f, 0f, h,
                intArrayOf(Color.rgb(8, 40, 20), Color.rgb(2, 10, 6), Color.rgb(6, 30, 16)),
                null, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, w, h, paint)

            paint.shader = null
            paint.color = Color.rgb(57, 255, 75)
            paint.typeface = Typeface.MONOSPACE
            val step = w / 18f
            paint.textSize = step * 0.7f
            val random = java.util.Random(7)
            var x = step / 3f
            while (x < w) {
                var y = random.nextFloat() * h
                for (n in 0 until 14) {
                    paint.alpha = 6 + n * 3
                    canvas.drawText(if (random.nextBoolean()) "1" else "0", x, y % h, paint)
                    y += step
                }
                x += step
            }
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(filter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.OPAQUE
    }
}

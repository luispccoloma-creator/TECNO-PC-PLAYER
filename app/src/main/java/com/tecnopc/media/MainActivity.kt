package com.tecnopc.media

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.provider.Settings
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import org.json.JSONObject
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer

class MainActivity : Activity() {
    private lateinit var vlc: LibVLC
    private lateinit var player: MediaPlayer
    private lateinit var list: ListView
    private lateinit var title: TextView
    private lateinit var play: Button
    private lateinit var musicTab: Button
    private lateinit var videoTab: Button
    private lateinit var video: VideoView
    private lateinit var wave: WaveView
    private lateinit var seekRow: LinearLayout
    private lateinit var seek: SeekBar
    private lateinit var time: TextView
    private var dragging = false
    private var controlsShown = true
    private var fullButtonOn = false
    private lateinit var fullButton: Button
    private lateinit var rotateButton: Button
    private lateinit var rootView: LinearLayout
    private var fullMode = false
    private var isFull = false
    private val fullHidden = mutableListOf<View>()
    private lateinit var backRow: LinearLayout
    private lateinit var controlsRow: LinearLayout
    private val rain = HackerBackground()

    // Reloj de la animacion y de la barra de avance
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            rain.phase += 1
            rain.invalidateSelf()
            updateProgress()
            handler.postDelayed(this, 100)
        }
    }
    private lateinit var screen: FrameLayout
    private lateinit var art: ImageView
    private lateinit var back: Button
    private lateinit var empty: TextView
    private var loadNumber = 0

    private val entries = mutableListOf<Pair<String, Uri>>()
    private var index = -1
    private var showingVideos = false
    private var current: Pair<String, Uri>? = null
    private var currentIsVideo = false
    private var file: ParcelFileDescriptor? = null

    // Caratulas: se cargan en segundo plano y se guardan en memoria
    private val pool = Executors.newFixedThreadPool(2) { task ->
        Thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }
    }
    private val covers = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }
    private val noCover = mutableSetOf<String>()
    private val loading = mutableSetOf<String>()

    private var updating = false
    private val installAction = "com.tecnopc.media.INSTALL"

    // Respuesta de Android mientras instala la actualizacion
    private val installReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    if (confirm != null) startActivity(confirm)
                }
                PackageInstaller.STATUS_SUCCESS -> toast("Actualización instalada")
                else -> toast("No se instaló la actualización")
            }
        }
    }

    private val green = Color.rgb(57, 255, 75)
    private val dark = Color.rgb(15, 35, 23)

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        vlc = LibVLC(this)
        player = MediaPlayer(vlc)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rain
            // Deja libre la zona de la camara y de los botones del telefono
            setOnApplyWindowInsetsListener { v, i ->
                @Suppress("DEPRECATION")
                if (isFull) v.setPadding(0, 0, 0, 0)
                else v.setPadding(dp(12), i.systemWindowInsetTop + dp(8), dp(12), i.systemWindowInsetBottom + dp(8))
                i
            }
        }
        rootView = root
        setContentView(root)

        // Logo y titulo
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER }
        header.addView(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher) },
            LinearLayout.LayoutParams(dp(52), dp(52)).apply { rightMargin = dp(10) })
        header.addView(label("TecnoPC Media", 24f).apply { setTypeface(null, Typeface.BOLD) })
        root.addView(header)

        // Boton Atras: solo se ve mientras hay algo abierto
        backRow = LinearLayout(this)
        root.addView(backRow)
        back = button(backRow, "⬅ Atrás") { closeScreen() }
        back.visibility = View.GONE
        fullButton = button(backRow, "⛶ Completa") { toggleFull() }
        rotateButton = button(backRow, "🔄 Girar") { rotate() }

        // Pantalla de tamaño fijo: video, o caratula si es musica
        screen = FrameLayout(this)
        screen.visibility = View.GONE
        // Video con el reproductor del propio Android
        video = VideoView(this)
        screen.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        video.setOnPreparedListener {
            video.start()
            showPlaying(true)
        }
        video.setOnCompletionListener { move(1) }
        video.setOnErrorListener { _, _, _ ->
            showPlaying(false)
            toast("Este teléfono no puede reproducir ese formato de vídeo")
            true
        }
        art = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        screen.addView(art, FrameLayout.LayoutParams(-1, -1))
        wave = WaveView(this)
        screen.addView(wave, FrameLayout.LayoutParams(-1, dp(60), Gravity.BOTTOM))
        root.addView(screen, LinearLayout.LayoutParams(-1, dp(230)))

        list = ListView(this).apply {
            divider = null
            cacheColorHint = Color.TRANSPARENT
            adapter = MediaAdapter()
            setOnItemClickListener { _, _, position, _ ->
                index = position
                start(entries[position], showingVideos)
            }
        }
        empty = label("No hay archivos para mostrar.\nElige otra carpeta o revisa los permisos.", 15f)
        val holder = FrameLayout(this)
        holder.addView(list, FrameLayout.LayoutParams(-1, -1))
        holder.addView(empty, FrameLayout.LayoutParams(-1, -2))
        list.emptyView = empty
        root.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))

        title = label("Selecciona una canción o vídeo", 15f).apply {
            maxLines = 2
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(title)

        seekRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        seek = SeekBar(this).apply { max = 1000 }
        time = label("00:00 / 00:00", 12f)
        seekRow.addView(seek, LinearLayout.LayoutParams(0, dp(36), 1f))
        seekRow.addView(time)
        seekRow.visibility = View.GONE
        root.addView(seekRow)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {}
            override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                if (currentIsVideo) {
                    if (video.duration > 0)
                        video.seekTo((video.duration.toLong() * bar.progress / 1000).toInt())
                } else if (player.length > 0) {
                    player.time = player.length * bar.progress / 1000
                }
            }
        })

        val controls = LinearLayout(this)
        controlsRow = controls
        root.addView(controls)
        button(controls, "⏮ Anterior") { move(-1) }
        play = button(controls, "▶ Play") { togglePlay() }
        button(controls, "Siguiente ⏭") { move(1) }

        val extra = LinearLayout(this)
        root.addView(extra)
        button(extra, "📂 Abrir archivo") { openFile() }
        button(extra, "↻ Actualizar") { checkUpdate(true) }

        // Pestanas en la parte de abajo
        val tabs = LinearLayout(this)
        root.addView(tabs)
        musicTab = button(tabs, "♫ Música") { chooseSource(false) }
        videoTab = button(tabs, "🎬 Vídeos") { chooseSource(true) }

        fullHidden.addAll(listOf(header, holder, title, extra, tabs))
        // Con el celular de lado, un toque muestra u oculta los botones
        screen.setOnClickListener {
            controlsShown = !controlsShown
            applyLayout()
        }
        // Mantener presionado un archivo permite borrarlo
        list.setOnItemLongClickListener { _, _, position, _ ->
            askDelete(entries[position])
            true
        }

        player.setEventListener { e ->
            val type = e.type
            runOnUiThread {
                when (type) {
                    MediaPlayer.Event.Playing -> if (!currentIsVideo) showPlaying(true)
                    MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped ->
                        if (!currentIsVideo) showPlaying(false)
                    MediaPlayer.Event.EndReached -> move(1)
                    MediaPlayer.Event.EncounteredError ->
                        toast("No se pudo reproducir este archivo")
                }
            }
        }

        load(false)
        requestMedia()

        val filter = IntentFilter(installAction)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(installReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(installReceiver, filter)
        }
        // Al abrir la app avisa solo si hay una version nueva
        checkUpdate(false)
    }

    private fun buildNumber(version: String) = version.substringAfterLast('.').toIntOrNull() ?: 0

    private fun checkUpdate(manual: Boolean) {
        if (manual) toast("Buscando actualizaciones...")
        thread {
            try {
                val link = URL("https://api.github.com/repos/luispccoloma-creator/TECNO-PC-PLAYER/releases/latest")
                val connection = link.openConnection() as HttpURLConnection
                connection.connectTimeout = 15000
                connection.readTimeout = 15000
                val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                val latest = json.getString("tag_name").removePrefix("v")
                val apk = json.getJSONArray("assets").getJSONObject(0).getString("browser_download_url")
                @Suppress("DEPRECATION")
                val installed = packageManager.getPackageInfo(packageName, 0).versionName ?: "0"
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (buildNumber(latest) > buildNumber(installed)) {
                        AlertDialog.Builder(this)
                            .setTitle("Hay una actualización")
                            .setMessage("Versión nueva: $latest\nTu versión: $installed")
                            .setPositiveButton("Actualizar") { _, _ -> downloadAndInstall(apk) }
                            .setNegativeButton("Más tarde", null)
                            .show()
                    } else if (manual) {
                        toast("Ya tienes la última versión ($installed)")
                    }
                }
            } catch (e: Exception) {
                if (manual) runOnUiThread { toast("No se pudo buscar. Revisa tu Internet.") }
            }
        }
    }

    private fun downloadAndInstall(apk: String) {
        if (!packageManager.canRequestPackageInstalls()) {
            toast("Activa el permiso y vuelve a tocar Actualizar")
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:$packageName")))
            return
        }
        if (updating) return
        updating = true
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
        }
        val status = TextView(this).apply {
            text = "Conectando..."
            gravity = Gravity.CENTER
            textSize = 16f
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(16))
            addView(bar, LinearLayout.LayoutParams(-1, -2))
            addView(status)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Descargando actualización")
            .setView(panel)
            .setCancelable(false)
            .show()
        thread {
            try {
                val installer = packageManager.packageInstaller
                val id = installer.createSession(
                    PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
                installer.openSession(id).use { session ->
                    val connection = URL(apk).openConnection() as HttpURLConnection
                    connection.connectTimeout = 15000
                    connection.readTimeout = 30000
                    connection.inputStream.use { input ->
                        session.openWrite("update.apk", 0, -1).use { output ->
                            val total = connection.contentLengthLong
                            val buffer = ByteArray(64 * 1024)
                            var done = 0L
                            var shown = -1
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                done += count
                                if (total > 0) {
                                    val percent = (done * 100 / total).toInt()
                                    if (percent != shown) {
                                        shown = percent
                                        runOnUiThread {
                                            bar.isIndeterminate = false
                                            bar.progress = percent
                                            status.text = "$percent %  (${done / 1048576} de ${total / 1048576} MB)"
                                        }
                                    }
                                }
                            }
                            session.fsync(output)
                        }
                    }
                    var flags = PendingIntent.FLAG_UPDATE_CURRENT
                    if (Build.VERSION.SDK_INT >= 31) flags = flags or PendingIntent.FLAG_MUTABLE
                    val result = PendingIntent.getBroadcast(this, id,
                        Intent(installAction).setPackage(packageName), flags)
                    session.commit(result.intentSender)
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Falló la descarga. Inténtalo otra vez.") }
            } finally {
                updating = false
                runOnUiThread { if (!isFinishing && !isDestroyed) dialog.dismiss() }
            }
        }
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
        index = -1
        loadNumber++
        (list.adapter as BaseAdapter).notifyDataSetChanged()

        val folder = prefs().getString(folderKey(videos), null)
        if (folder != null) {
            loadFolder(Uri.parse(folder), videos, loadNumber)
            return
        }

        loadPhone(videos, loadNumber)
    }

    private fun loadPhone(videos: Boolean, number: Int) {
        val base = if (videos) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        thread {
            val found = mutableListOf<Pair<String, Uri>>()
            try {
                contentResolver.query(base,
                    arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                    null, null, MediaStore.MediaColumns.DATE_ADDED + " DESC")?.use { c ->
                    while (c.moveToNext()) {
                        val uri = Uri.withAppendedPath(base, c.getLong(0).toString())
                        found.add((c.getString(1) ?: "Sin título") to uri)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Concede permiso para acceder a tus archivos") }
            }
            runOnUiThread { showEntries(found, number) }
        }
    }

    private fun showEntries(found: List<Pair<String, Uri>>, number: Int) {
        if (number != loadNumber || isDestroyed) return
        entries.clear()
        entries.addAll(found)
        (list.adapter as BaseAdapter).notifyDataSetChanged()
        index = entries.indexOfFirst { it.second == current?.second }
    }

    private fun prefs() = getSharedPreferences("tecnopc", Context.MODE_PRIVATE)

    private fun folderKey(videos: Boolean) = if (videos) "carpetaVideos" else "carpetaMusica"

    private fun chooseSource(videos: Boolean) {
        load(videos)
        val kind = if (videos) "vídeos" else "música"
        val options = arrayOf("📁 Elegir carpeta (celular o Micro SD)", "📱 Ver todo (celular y Micro SD)")
        AlertDialog.Builder(this)
            .setTitle("¿De dónde quieres ver $kind?")
            .setItems(options) { _, which ->
                if (which == 0) {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),
                        if (videos) 10 else 9)
                } else {
                    prefs().edit().remove(folderKey(videos)).apply()
                    load(videos)
                }
            }
            .show()
    }

    // Busca en la carpeta elegida y en sus subcarpetas
    private fun loadFolder(tree: Uri, videos: Boolean, number: Int) {
        thread {
            val found = mutableListOf<Pair<String, Uri>>()
            val wanted = if (videos) "video/" else "audio/"
            try {
                val pending = mutableListOf(DocumentsContract.getTreeDocumentId(tree))
                while (pending.isNotEmpty() && number == loadNumber) {
                    val children = DocumentsContract.buildChildDocumentsUriUsingTree(
                        tree, pending.removeAt(0))
                    contentResolver.query(children, arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
                        while (c.moveToNext()) {
                            val id = c.getString(0)
                            val name = c.getString(1) ?: "Sin título"
                            val mime = c.getString(2) ?: ""
                            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) pending.add(id)
                            else if (mime.startsWith(wanted))
                                found.add(name to DocumentsContract.buildDocumentUriUsingTree(tree, id))
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { toast("No se pudo leer la carpeta. Elígela otra vez.") }
            }
            runOnUiThread { showEntries(found.sortedBy { it.first.lowercase() }, number) }
        }
    }

    private fun closeScreen() {
        player.stop()
        video.stopPlayback()
        current = null
        screen.visibility = View.GONE
        back.visibility = View.GONE
        title.text = "Selecciona una canción o vídeo"
        seekRow.visibility = View.GONE
        showPlaying(false)
        fullButtonOn = false
        fullMode = false
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        applyLayout()
    }

    private fun sideways() = resources.configuration.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE

    // Pantalla completa sin girar (o salir de ella)
    private fun toggleFull() {
        if (isFull) {
            fullMode = false
            if (sideways()) {
                fullButtonOn = false
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        } else {
            fullMode = true
            controlsShown = false
        }
        applyLayout()
    }

    // Vira el video de lado o lo regresa, sin mover el celular
    private fun rotate() {
        fullButtonOn = !sideways()
        if (!fullButtonOn) fullMode = isFull
        requestedOrientation = if (fullButtonOn) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

    private fun applyLayout() {
        val isVideo = current != null && currentIsVideo
        val full = isVideo && (fullMode || sideways())
        isFull = full
        fullButton.visibility = if (isVideo) View.VISIBLE else View.GONE
        rotateButton.visibility = if (isVideo) View.VISIBLE else View.GONE
        fullButton.text = if (full) "✖ Salir" else "⛶ Completa"
        screen.setBackgroundColor(if (isVideo) Color.BLACK else Color.TRANSPARENT)
        if (full) rootView.setPadding(0, 0, 0, 0) else rootView.requestApplyInsets()
        fullHidden.forEach { it.visibility = if (full) View.GONE else View.VISIBLE }
        val buttons = !full || controlsShown
        backRow.visibility = if (buttons) View.VISIBLE else View.GONE
        controlsRow.visibility = if (buttons) View.VISIBLE else View.GONE
        seekRow.visibility = if (current != null && buttons) View.VISIBLE else View.GONE
        screen.layoutParams = if (full) LinearLayout.LayoutParams(-1, 0, 1f)
        else LinearLayout.LayoutParams(-1, dp(230))
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (full)
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        else 0
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        controlsShown = false
        applyLayout()
    }

    private var toDelete: Uri? = null

    private fun askDelete(item: Pair<String, Uri>) {
        // Desde Android 11 la confirmacion la muestra el propio telefono
        if (Build.VERSION.SDK_INT >= 30 && !DocumentsContract.isDocumentUri(this, item.second)) {
            delete(item.second)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("¿Borrar este archivo?")
            .setMessage(item.first + "\n\nSe borrará para siempre.")
            .setPositiveButton("Borrar") { _, _ -> delete(item.second) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun delete(uri: Uri) {
        toDelete = uri
        try {
            if (current?.second == uri) closeScreen()
            if (DocumentsContract.isDocumentUri(this, uri)) {
                if (DocumentsContract.deleteDocument(contentResolver, uri)) deleted()
                else toast("No se pudo borrar")
            } else if (Build.VERSION.SDK_INT >= 30) {
                val request = MediaStore.createDeleteRequest(contentResolver, listOf(uri))
                startIntentSenderForResult(request.intentSender, 11, null, 0, 0, 0)
            } else if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(
                    Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 12)
                toast("Acepta el permiso y vuelve a intentarlo")
            } else {
                if (contentResolver.delete(uri, null, null) > 0) deleted()
                else toast("No se pudo borrar")
            }
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= 29 && e is android.app.RecoverableSecurityException) {
                startIntentSenderForResult(
                    e.userAction.actionIntent.intentSender, 13, null, 0, 0, 0)
            } else {
                toast("No se pudo borrar. Si usas una carpeta, elígela otra vez.")
            }
        }
    }

    private fun deleted() {
        toast("Archivo borrado")
        load(showingVideos)
    }

    private fun showPlaying(playing: Boolean) {
        play.text = if (playing) "Ⅱ Pausa" else "▶ Play"
        wave.moving = playing && !currentIsVideo
        wave.invalidate()
        if (playing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun clock(ms: Long): String {
        val seconds = ms / 1000
        return String.format("%02d:%02d", seconds / 60, seconds % 60)
    }

    private fun updateProgress() {
        if (current == null) return
        val total = if (currentIsVideo) video.duration.toLong() else player.length
        val now = if (currentIsVideo) video.currentPosition.toLong() else player.time
        if (total <= 0) return
        if (!dragging) seek.progress = (now * 1000 / total).toInt()
        time.text = "${clock(now)} / ${clock(total)}"
    }

    // El boton atras del telefono tambien vuelve a la lista
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (screen.visibility == View.VISIBLE) closeScreen()
        else @Suppress("DEPRECATION") super.onBackPressed()
    }

    // Cada fila: caratula a la izquierda y nombre a la derecha
    private inner class MediaAdapter : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(position: Int): Any = entries[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, old: View?, parent: ViewGroup): View {
            val row = old as? LinearLayout ?: LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(6), dp(4), dp(6))
                addView(ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }, LinearLayout.LayoutParams(dp(84), dp(60)).apply { rightMargin = dp(12) })
                addView(TextView(context).apply {
                    setTextColor(Color.WHITE)
                    textSize = 15f
                    maxLines = 2
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            val item = entries[position]
            (row.getChildAt(1) as TextView).text = item.first
            showCover(row.getChildAt(0) as ImageView, item.second)
            return row
        }
    }

    private fun showCover(image: ImageView, uri: Uri) {
        val key = uri.toString()
        image.tag = key
        val saved = covers.get(key)
        if (saved != null) {
            image.setImageBitmap(saved)
            return
        }
        // Imagen de reserva si el archivo no tiene caratula
        image.setImageResource(R.mipmap.ic_launcher)
        if (key in noCover || !loading.add(key)) return
        pool.execute {
            val bitmap = readCover(uri, 256)
            runOnUiThread {
                loading.remove(key)
                if (bitmap == null) {
                    noCover.add(key)
                } else {
                    covers.put(key, bitmap)
                    (list.adapter as BaseAdapter).notifyDataSetChanged()
                }
            }
        }
    }

    private fun readCover(uri: Uri, side: Int): Bitmap? {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(this, uri)
            val picture = reader.embeddedPicture
            val full = if (picture != null) BitmapFactory.decodeByteArray(picture, 0, picture.size)
            else if (reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != null)
                reader.frameAtTime
            else null
            if (full != null) {
                val scale = minOf(1f, side.toFloat() / maxOf(full.width, full.height))
                return Bitmap.createScaledBitmap(full,
                    maxOf(1, (full.width * scale).toInt()),
                    maxOf(1, (full.height * scale).toInt()), true)
            }
        } catch (e: Exception) {
            // Se intenta con la miniatura de Android
        } finally {
            reader.release()
        }
        return try {
            if (Build.VERSION.SDK_INT >= 29)
                contentResolver.loadThumbnail(uri, Size(side, side), null)
            else null
        } catch (e: Exception) {
            null
        }
    }

    private fun start(item: Pair<String, Uri>, isVideo: Boolean) {
        try {
            player.stop()
            video.stopPlayback()
            file?.close()
            file = null

            current = item
            currentIsVideo = isVideo
            title.text = item.first
            screen.visibility = View.VISIBLE
            back.visibility = View.VISIBLE
            seekRow.visibility = View.VISIBLE
            seek.progress = 0
            time.text = "00:00 / 00:00"
            video.visibility = if (isVideo) View.VISIBLE else View.GONE
            art.visibility = if (isVideo) View.GONE else View.VISIBLE
            wave.visibility = if (isVideo) View.GONE else View.VISIBLE
            showPlaying(false)
            if (!isVideo) {
                fullButtonOn = false
                fullMode = false
            }
            requestedOrientation = when {
                !isVideo -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                fullButtonOn -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
            }
            applyLayout()

            if (isVideo) {
                video.setVideoURI(item.second)
            } else {
                showBigCover(item.second)
                file = contentResolver.openFileDescriptor(item.second, "r")
                val descriptor = file?.fileDescriptor ?: return toast("No se pudo abrir el archivo")
                val media = Media(vlc, descriptor)
                player.media = media
                media.release()
                player.play()
            }
        } catch (e: Exception) {
            toast("No se pudo abrir el archivo")
        }
    }

    private fun showBigCover(uri: Uri) {
        art.tag = uri.toString()
        art.setImageResource(R.mipmap.ic_launcher)
        thread {
            val bitmap = readCover(uri, 640) ?: return@thread
            runOnUiThread { if (art.tag == uri.toString()) art.setImageBitmap(bitmap) }
        }
    }

    private fun togglePlay() {
        val item = current
        when {
            item == null -> move(1)
            currentIsVideo -> if (video.isPlaying) {
                video.pause()
                showPlaying(false)
            } else {
                video.start()
                showPlaying(true)
            }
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
        if (requestCode == 11 || requestCode == 13) {
            if (resultCode == RESULT_OK) {
                if (requestCode == 11) deleted() else toDelete?.let { delete(it) }
            }
            return
        }
        val uri = data?.data
        if ((requestCode == 9 || requestCode == 10) && resultCode == RESULT_OK && uri != null) {
            val videos = requestCode == 10
            contentResolver.takePersistableUriPermission(uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            prefs().edit().putString(folderKey(videos), uri.toString()).apply()
            load(videos)
            return
        }
        if (requestCode != 8 || resultCode != RESULT_OK || uri == null) return
        var name = "Archivo"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0) ?: name
        }
        index = -1
        val isAudio = contentResolver.getType(uri)?.startsWith("audio") == true
        video.post { start(name to uri, !isAudio) }
    }

    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onStop() {
        handler.removeCallbacks(tick)
        if (currentIsVideo && video.isPlaying) {
            video.pause()
            showPlaying(false)
        }
        super.onStop()
    }

    override fun onDestroy() {
        unregisterReceiver(installReceiver)
        pool.shutdownNow()
        player.setEventListener(null)
        player.stop()
        video.stopPlayback()
        player.release()
        vlc.release()
        file?.close()
        super.onDestroy()
    }

    // Barras que se mueven mientras suena la musica
    private class WaveView(context: Context) : View(context) {
        var moving = false
        private val paint = Paint().apply { color = Color.argb(210, 57, 255, 75) }

        override fun onDraw(canvas: Canvas) {
            val bars = 28
            val step = width / bars.toFloat()
            val t = android.os.SystemClock.uptimeMillis() / 160.0
            for (i in 0 until bars) {
                val level = if (moving)
                    0.15 + 0.85 * Math.abs(Math.sin(t + i * 0.7) * Math.cos(t * 0.6 + i * 0.31))
                else 0.08
                canvas.drawRect(i * step + 2, height - (height * level).toFloat(),
                    (i + 1) * step - 2, height.toFloat(), paint)
            }
            if (moving) postInvalidateDelayed(50)
        }
    }

    // Fondo "hacker": degradado verde oscuro con codigo 0 y 1
    private class HackerBackground : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var phase = 0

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
                    canvas.drawText(if (random.nextBoolean()) "1" else "0", x, (y + phase * step / 6f) % h, paint)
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

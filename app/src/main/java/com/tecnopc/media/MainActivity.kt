package com.tecnopc.media

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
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

// Mantiene la musica sonando cuando se minimiza la app
class PlayerService : Service() {
    companion object { var notification: Notification? = null }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val shown = notification
        if (shown == null) stopSelf()
        else if (Build.VERSION.SDK_INT >= 29)
            startForeground(1, shown, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(1, shown)
        return START_NOT_STICKY
    }
}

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
    private var videoRatio = android.util.Rational(16, 9)
    private var fullButtonOn = false
    private lateinit var fullButton: Button
    private lateinit var rotateButton: Button
    private lateinit var rootView: LinearLayout
    private var fullMode = false
    private var isFull = false

    // Paginas: 0 Biblioteca, 1 Reproductor, 2 Ajustes
    private var page = 0
    private var resumeAt = 0
    private var search = ""
    private var searchOpen = false
    private val allEntries = mutableListOf<Pair<String, Uri>>()
    private var queue = listOf<Pair<String, Uri>>()
    private val durations = java.util.concurrent.ConcurrentHashMap<String, String>()
    private lateinit var header: LinearLayout
    private lateinit var searchBox: EditText
    private lateinit var topTabs: LinearLayout
    private lateinit var holder: FrameLayout
    private lateinit var settingsPage: ScrollView
    private lateinit var miniBar: LinearLayout
    private lateinit var miniCover: ImageView
    private lateinit var miniTitle: TextView
    private lateinit var miniPlay: Button
    private lateinit var bottomNav: LinearLayout
    private val navButtons = mutableListOf<Button>()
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

    private lateinit var session: MediaSession
    private var serviceStarted = false
    private var notificationArt: Bitmap? = null
    private val controlAction = "com.tecnopc.media.CONTROL"

    // Botones de la notificacion (Android 12 o anterior)
    private val controlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra("what", 0)) {
                1 -> move(-1)
                2 -> togglePlay()
                3 -> move(1)
            }
        }
    }

    private fun createSession() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("player", "Reproductor", NotificationManager.IMPORTANCE_LOW))
        session = MediaSession(this, "TecnoPC")
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { if (!player.isPlaying) togglePlay() }
            override fun onPause() { player.pause() }
            override fun onSkipToNext() { move(1) }
            override fun onSkipToPrevious() { move(-1) }
            override fun onSeekTo(pos: Long) {
                player.time = pos
                updateNotification(player.isPlaying, pos)
            }
        })
        session.isActive = true
        val filter = IntentFilter(controlAction)
        if (Build.VERSION.SDK_INT >= 33)
            registerReceiver(controlReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(controlReceiver, filter)
    }

    private fun control(what: Int, icon: Int, name: String): Notification.Action {
        val intent = PendingIntent.getBroadcast(this, what,
            Intent(controlAction).setPackage(packageName).putExtra("what", what),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        @Suppress("DEPRECATION")
        return Notification.Action.Builder(icon, name, intent).build()
    }

    private fun updateNotification(playing: Boolean, position: Long = player.time) {
        val item = current ?: return
        if (currentIsVideo) return
        // La duracion es la que dibuja la barra para adelantar
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, clean(item.first))
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "TecnoPC Media")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, maxOf(0L, player.length))
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, notificationArt)
            .build())
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                maxOf(0L, position), if (playing) 1f else 0f)
            .build())

        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, "player")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(clean(item.first))
            .setContentText("TecnoPC Media")
            .setLargeIcon(notificationArt)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(control(1, android.R.drawable.ic_media_previous, "Anterior"))
            .addAction(control(2, if (playing) android.R.drawable.ic_media_pause
                else android.R.drawable.ic_media_play, "Play"))
            .addAction(control(3, android.R.drawable.ic_media_next, "Siguiente"))
            .setStyle(Notification.MediaStyle()
                .setMediaSession(session.sessionToken)
                .setShowActionsInCompactView(0, 1, 2))
            .build()

        PlayerService.notification = notification
        try {
            if (!serviceStarted) {
                startForegroundService(Intent(this, PlayerService::class.java))
                serviceStarted = true
            } else {
                getSystemService(NotificationManager::class.java).notify(1, notification)
            }
        } catch (e: Exception) {
            serviceStarted = false
        }
    }

    private fun removeNotification() {
        stopService(Intent(this, PlayerService::class.java))
        getSystemService(NotificationManager::class.java).cancel(1)
        serviceStarted = false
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
        createSession()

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

        // Cabecera: menu, nombre y lupa
        header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        flat(header, "☰", 24f, dp(48)) { showPage(2) }
        header.addView(label("TecnoPC Media", 22f).apply {
            setTypeface(null, Typeface.BOLD_ITALIC)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        flat(header, "🔍", 20f, dp(48)) { toggleSearch() }
        root.addView(header)

        searchBox = EditText(this).apply {
            hint = "Buscar..."
            isSingleLine = true
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            visibility = View.GONE
        }
        searchBox.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(t: android.text.Editable?) {
                search = t?.toString() ?: ""
                filterEntries()
            }
        })
        root.addView(searchBox)

        topTabs = LinearLayout(this)
        root.addView(topTabs)
        musicTab = button(topTabs, "♫  Música") { chooseSource(false) }
        videoTab = button(topTabs, "🎬  Vídeos") { chooseSource(true) }

        // Boton Atras: solo se ve mientras hay algo abierto
        backRow = LinearLayout(this)
        root.addView(backRow)
        back = button(backRow, "⬅ Atrás") { showPage(0) }
        back.visibility = View.GONE
        fullButton = button(backRow, "⛶ Completa") { toggleFull() }
        rotateButton = button(backRow, "🔄 Girar") { rotate() }

        // Pantalla de tamaño fijo: video, o caratula si es musica
        screen = FrameLayout(this)
        screen.visibility = View.GONE
        // Video con el reproductor del propio Android
        video = VideoView(this)
        screen.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        video.setOnPreparedListener { mp ->
            // La ventana flotante toma la forma del video (dentro de lo que Android permite)
            if (mp.videoWidth > 0 && mp.videoHeight > 0) {
                val shape = mp.videoWidth.toFloat() / mp.videoHeight
                videoRatio = android.util.Rational(
                    (shape.coerceIn(0.45f, 2.3f) * 1000).toInt(), 1000)
            }
            if (resumeAt > 0) video.seekTo(resumeAt)
            resumeAt = 0
            if (page == 1) {
                video.start()
                showPlaying(true)
            }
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
            setOnItemClickListener { _, _, position, _ -> playAt(position) }
        }
        empty = label("No hay archivos para mostrar.\nElige otra carpeta o revisa los permisos.", 15f)
        holder = FrameLayout(this)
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

        controlsRow = LinearLayout(this)
        root.addView(controlsRow)
        button(controlsRow, "⏮ Anterior") { move(-1) }
        play = button(controlsRow, "▶ Play") { togglePlay() }
        button(controlsRow, "Siguiente ⏭") { move(1) }

        // Pagina de ajustes
        val options = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wide(options, "📁 Carpeta de música") { showPage(0); chooseSource(false) }
        wide(options, "📁 Carpeta de vídeos") { showPage(0); chooseSource(true) }
        wide(options, "📂 Abrir archivo") { openFile() }
        wide(options, "↻ Actualizar") { checkUpdate(true) }
        @Suppress("DEPRECATION")
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        options.addView(label("Versión $version", 13f).apply { setPadding(0, dp(16), 0, 0) })
        settingsPage = ScrollView(this)
        settingsPage.addView(options)
        root.addView(settingsPage, LinearLayout.LayoutParams(-1, 0, 1f))

        // Mini reproductor
        miniBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = card(Color.rgb(20, 32, 24))
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener { showPage(1) }
        }
        miniCover = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        miniBar.addView(miniCover, LinearLayout.LayoutParams(dp(46), dp(46)).apply { rightMargin = dp(10) })
        miniTitle = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 2
        }
        miniBar.addView(miniTitle, LinearLayout.LayoutParams(0, -2, 1f))
        flat(miniBar, "⏭", 22f, dp(48)) { move(1) }
        miniPlay = flat(miniBar, "▶", 22f, dp(48)) {
            if (currentIsVideo) showPage(1) else togglePlay()
        }
        root.addView(miniBar)

        // Menu inferior
        bottomNav = LinearLayout(this)
        listOf("⌂\nBiblioteca", "▶\nReproductor", "⚙\nAjustes").forEachIndexed { number, text ->
            val b = flat(bottomNav, text, 12f, 0) { showPage(number) }
            b.layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f)
            navButtons.add(b)
        }
        root.addView(bottomNav)

        fullHidden.addAll(listOf(header, topTabs, title, bottomNav))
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
                    MediaPlayer.Event.Playing -> if (!currentIsVideo) {
                        showPlaying(true)
                        updateNotification(true)
                    }
                    MediaPlayer.Event.Paused -> if (!currentIsVideo) {
                        showPlaying(false)
                        updateNotification(false)
                    }
                    MediaPlayer.Event.Stopped -> if (!currentIsVideo) showPlaying(false)
                    MediaPlayer.Event.LengthChanged -> updateNotification(player.isPlaying)
                    MediaPlayer.Event.EndReached -> move(1)
                    MediaPlayer.Event.EncounteredError ->
                        toast("No se pudo reproducir este archivo")
                }
            }
        }

        load(false)
        requestMedia()
        showPage(0)

        val filter = IntentFilter(installAction)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(installReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(installReceiver, filter)
        }
        // Al abrir la app avisa solo si hay una version nueva
        checkUpdate(false)
    }

    private fun card(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(14).toFloat()
    }

    // Boton sin borde (iconos y menu inferior)
    private fun flat(parent: LinearLayout, s: String, size: Float, width: Int, action: () -> Unit): Button {
        val b = Button(this).apply {
            text = s
            textSize = size
            isAllCaps = false
            setTextColor(green)
            background = null
            minWidth = 0
            minimumWidth = 0
            setPadding(0, 0, 0, 0)
            setOnClickListener { action() }
        }
        parent.addView(b, LinearLayout.LayoutParams(width, dp(52)))
        return b
    }

    private fun wide(parent: LinearLayout, s: String, action: () -> Unit) {
        val row = LinearLayout(this)
        button(row, s, action)
        parent.addView(row)
    }

    private fun clean(name: String) = name.substringBeforeLast('.')

    private fun showPage(number: Int) {
        if (number != 1 && page == 1 && current != null && currentIsVideo) {
            // Al salir del reproductor el video queda en pausa
            resumeAt = video.currentPosition
            video.pause()
            showPlaying(false)
        }
        page = number
        fullMode = false
        fullButtonOn = false
        requestedOrientation = if (number == 1 && current != null && currentIsVideo)
            ActivityInfo.SCREEN_ORIENTATION_SENSOR
        else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        applyLayout()
    }

    private fun toggleSearch() {
        showPage(0)
        searchOpen = !searchOpen
        if (!searchOpen) searchBox.setText("")
        applyLayout()
        if (searchOpen) searchBox.requestFocus()
    }

    private fun filterEntries() {
        entries.clear()
        entries.addAll(allEntries.filter { it.first.contains(search, ignoreCase = true) })
        (list.adapter as BaseAdapter).notifyDataSetChanged()
        index = queue.indexOfFirst { it.second == current?.second }
    }

    private fun playAt(position: Int) {
        queue = entries.toList()
        index = position
        start(queue[position], showingVideos)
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
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.POST_NOTIFICATIONS)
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
        allEntries.clear()
        entries.clear()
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
        allEntries.clear()
        allEntries.addAll(found)
        filterEntries()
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
        resumeAt = 0
        removeNotification()
        screen.visibility = View.GONE
        back.visibility = View.GONE
        title.text = "Selecciona una canción o vídeo"
        showPlaying(false)
        showPage(0)
    }

    private fun floatingParams(): android.app.PictureInPictureParams {
        val playing = video.isPlaying
        val icon = android.graphics.drawable.Icon.createWithResource(this,
            if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
        val intent = PendingIntent.getBroadcast(this, 2,
            Intent(controlAction).setPackage(packageName).putExtra("what", 2),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val label = if (playing) "Pausa" else "Play"
        return android.app.PictureInPictureParams.Builder()
            .setAspectRatio(videoRatio)
            .setActions(listOf(android.app.RemoteAction(icon, label, label, intent)))
            .build()
    }

    // Al salir de la app con un video en marcha, queda flotando
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (page == 1 && current != null && currentIsVideo && video.isPlaying) {
            try {
                enterPictureInPictureMode(floatingParams())
            } catch (e: Exception) {
                toast("Este teléfono no permite la ventana flotante")
            }
        }
    }

    override fun onPictureInPictureModeChanged(
        floating: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(floating, newConfig)
        controlsShown = false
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
        val floating = isInPictureInPictureMode
        val full = isVideo && page == 1 && (fullMode || sideways() || floating)
        isFull = full
        fun show(v: View, yes: Boolean) { v.visibility = if (yes) View.VISIBLE else View.GONE }
        val buttons = page == 1 && !floating && (!full || controlsShown)

        fullHidden.forEach { show(it, !full) }
        show(header, !full)
        show(searchBox, page == 0 && searchOpen)
        show(topTabs, page == 0)
        show(holder, page == 0)
        show(settingsPage, page == 2)
        show(title, page == 1 && !full)
        show(screen, page == 1 && current != null)
        show(backRow, buttons)
        show(back, current != null)
        show(controlsRow, buttons)
        show(seekRow, buttons && current != null)
        show(fullButton, isVideo)
        show(rotateButton, isVideo)
        show(miniBar, page != 1 && current != null)
        fullButton.text = if (full) "✖ Salir" else "⛶ Completa"
        screen.setBackgroundColor(if (isVideo) Color.BLACK else Color.TRANSPARENT)
        // En el reproductor el video o la caratula usan todo el espacio libre
        screen.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        if (full) rootView.setPadding(0, 0, 0, 0) else rootView.requestApplyInsets()

        navButtons.forEachIndexed { number, b ->
            b.setTextColor(if (number == page) green else Color.LTGRAY)
        }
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
        queue = queue.filter { it.second != toDelete }
        toast("Archivo borrado")
        load(showingVideos)
    }

    private fun showPlaying(playing: Boolean) {
        play.text = if (playing) "Ⅱ Pausa" else "▶ Play"
        miniPlay.text = if (playing) "Ⅱ" else "▶"
        if (isInPictureInPictureMode) setPictureInPictureParams(floatingParams())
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
        if (isFull) toggleFull()
        else if (page != 0) showPage(0)
        else @Suppress("DEPRECATION") super.onBackPressed()
    }

    // Cada fila: caratula a la izquierda y nombre a la derecha
    private inner class MediaAdapter : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(position: Int): Any = entries[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, old: View?, parent: ViewGroup): View {
            val outer = old as? FrameLayout ?: FrameLayout(this@MainActivity).apply {
                setPadding(0, dp(4), 0, dp(4))
                val row = LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    background = card(Color.argb(225, 18, 24, 21))
                    setPadding(dp(8), dp(8), 0, dp(8))
                }
                row.addView(ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }, LinearLayout.LayoutParams(dp(58), dp(58)).apply { rightMargin = dp(12) })
                val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                texts.addView(TextView(context).apply {
                    setTextColor(Color.WHITE)
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 2
                })
                texts.addView(TextView(context).apply {
                    setTextColor(Color.LTGRAY)
                    textSize = 12f
                })
                row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(TextView(context).apply {
                    text = "⋮"
                    textSize = 24f
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(dp(42), dp(58)))
                addView(row)
            }
            val row = outer.getChildAt(0) as LinearLayout
            val texts = row.getChildAt(1) as LinearLayout
            val item = entries[position]
            (texts.getChildAt(0) as TextView).text = clean(item.first)
            (texts.getChildAt(1) as TextView).text =
                durations[item.second.toString()] ?: "TecnoPC"
            row.getChildAt(2).apply {
                isFocusable = false
                setOnClickListener { v -> showMenu(v, position) }
            }
            showCover(row.getChildAt(0) as ImageView, item.second)
            return outer
        }
    }

    private fun showMenu(anchor: View, position: Int) {
        val item = entries.getOrNull(position) ?: return
        PopupMenu(this, anchor).apply {
            menu.add("Reproducir")
            menu.add("Borrar")
            setOnMenuItemClickListener { choice ->
                if (choice.title == "Borrar") askDelete(item)
                else entries.indexOf(item).let { if (it >= 0) playAt(it) }
                true
            }
            show()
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
                    (list.adapter as BaseAdapter).notifyDataSetChanged()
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
            reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.let { durations[uri.toString()] = clock(it) }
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
            resumeAt = 0
            title.text = clean(item.first)
            miniTitle.text = clean(item.first)
            showMiniCover(item.second)
            if (isVideo) removeNotification()
            seek.progress = 0
            time.text = "00:00 / 00:00"
            video.visibility = if (isVideo) View.VISIBLE else View.GONE
            art.visibility = if (isVideo) View.GONE else View.VISIBLE
            wave.visibility = if (isVideo) View.GONE else View.VISIBLE
            showPlaying(false)
            // El video abre el reproductor; la musica sigue en la lista
            if (isVideo && page != 1) showPage(1)
            requestedOrientation = when {
                !isVideo -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                fullButtonOn -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
            }
            if (!isVideo) {
                fullButtonOn = false
                fullMode = false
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

    private fun showMiniCover(uri: Uri) {
        miniCover.tag = uri.toString()
        miniCover.setImageResource(R.mipmap.ic_launcher)
        notificationArt = BitmapFactory.decodeResource(resources, R.mipmap.ic_launcher)
        thread {
            val bitmap = readCover(uri, 320) ?: return@thread
            runOnUiThread {
                if (miniCover.tag == uri.toString()) {
                    miniCover.setImageBitmap(bitmap)
                    notificationArt = bitmap
                    if (serviceStarted) updateNotification(player.isPlaying)
                }
            }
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
        if (queue.isEmpty()) {
            if (entries.isNotEmpty()) playAt(0)
            return
        }
        index = if (index < 0) 0 else (index + delta + queue.size) % queue.size
        val videos = if (current != null) currentIsVideo else showingVideos
        start(queue[index], videos)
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
        queue = emptyList()
        val isAudio = contentResolver.getType(uri)?.startsWith("audio") == true
        rootView.post {
            start(name to uri, !isAudio)
            showPage(1)
        }
    }

    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onStop() {
        handler.removeCallbacks(tick)
        if (currentIsVideo && video.isPlaying) {
            resumeAt = video.currentPosition
            video.pause()
            showPlaying(false)
        }
        super.onStop()
    }

    override fun onDestroy() {
        unregisterReceiver(installReceiver)
        unregisterReceiver(controlReceiver)
        removeNotification()
        session.release()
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

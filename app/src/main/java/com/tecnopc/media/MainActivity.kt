package com.tecnopc.media

import android.Manifest
import android.app.Activity
import android.os.Bundle
import android.os.Build
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.*
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

class MainActivity : Activity() {
 private lateinit var vlc: LibVLC
 private lateinit var player: MediaPlayer
 private lateinit var root: LinearLayout
 private lateinit var list: LinearLayout
 private lateinit var title: TextView
 private lateinit var play: Button
 private lateinit var video: VLCVideoLayout
 private var entries = mutableListOf<Pair<String, Uri>>()
 private var index = -1
 private var isVideo = false
 private val green = Color.rgb(57,255,75)
 override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState)
  window.statusBarColor = Color.BLACK; window.navigationBarColor = Color.BLACK
  vlc = LibVLC(this, arrayListOf("--no-drop-late-frames")); player = MediaPlayer(vlc)
  root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(4,12,8)); setPadding(18,20,18,12) }; setContentView(root)
  text("TecnoPC Media",26,true)
  val tabs = LinearLayout(this); root.addView(tabs)
  button(tabs,"♫ Música") { load(false) }; button(tabs,"▣ Vídeos") { load(true) }
  val scroll = ScrollView(this); root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f)); list=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }; scroll.addView(list)
  video=VLCVideoLayout(this); root.addView(video,LinearLayout.LayoutParams(-1,0)); video.visibility=View.GONE
  title=text("Selecciona una canción o vídeo",16,false)
  val controls=LinearLayout(this).apply { gravity=Gravity.CENTER }; root.addView(controls)
  button(controls,"⏮") { move(-1) }; play=button(controls,"▶") { if(player.isPlaying) player.pause() else if(index>=0) player.play(); play.text=if(player.isPlaying) "Ⅱ" else "▶" }; button(controls,"⏭") { move(1) }
  button(root,"↻ Buscar actualización") { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://github.com/luispccoloma-creator/TECNO-PC-PLAYER/releases/latest"))) }
  requestMedia(); load(false)
 }
 private fun text(s:String,size:Int,bold:Boolean):TextView { val t=TextView(this).apply { text=s; textSize=size.toFloat(); setTextColor(green); gravity=Gravity.CENTER; setPadding(8,12,8,12); if(bold) setTypeface(null,Typeface.BOLD) }; root.addView(t); return t }
 private fun button(parent:LinearLayout,s:String,action:()->Unit):Button { val b=Button(this).apply { text=s; textSize=13f; isAllCaps=false; setTextColor(green); setBackgroundColor(Color.rgb(15,35,23)); setOnClickListener { action() } }; parent.addView(b,if(parent.orientation==LinearLayout.VERTICAL) LinearLayout.LayoutParams(-1,52).apply { setMargins(3,3,3,3) } else LinearLayout.LayoutParams(0,52,1f).apply { setMargins(3,3,3,3) }); return b }
 private fun requestMedia() { val p=if(Build.VERSION.SDK_INT>=33) arrayOf(Manifest.permission.READ_MEDIA_AUDIO,Manifest.permission.READ_MEDIA_VIDEO) else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE); val missing=p.filter { checkSelfPermission(it)!=PackageManager.PERMISSION_GRANTED }; if(missing.isNotEmpty()) requestPermissions(missing.toTypedArray(),7) }
 override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray) { super.onRequestPermissionsResult(requestCode,permissions,grantResults); if(requestCode==7) load(false) }
 private fun load(v:Boolean) { isVideo=v; entries.clear(); list.removeAllViews(); val uri=if(v) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
  try { contentResolver.query(uri,arrayOf(MediaStore.MediaColumns._ID,MediaStore.MediaColumns.DISPLAY_NAME),null,null,"${MediaStore.MediaColumns.DISPLAY_NAME} ASC")?.use { c -> while(c.moveToNext()) { val id=c.getLong(0); val name=c.getString(1)?:"Sin título"; entries.add(name to Uri.withAppendedPath(uri,id.toString())) } } } catch(e:SecurityException) { Toast.makeText(this,"Concede permiso para acceder a tus archivos",Toast.LENGTH_LONG).show() }
  entries.forEachIndexed { i,e -> val t=TextView(this).apply { text="${if(v) "▣" else "♫"}  ${e.first}"; setTextColor(Color.WHITE); textSize=15f; setPadding(12,18,8,18); setOnClickListener { start(i) } }; list.addView(t) }
 }
 private fun start(i:Int) { if(i !in entries.indices)return; index=i; player.stop(); if(isVideo) { video.visibility=View.VISIBLE; video.layoutParams=LinearLayout.LayoutParams(-1,220); player.attachViews(video,null,false,false) } else { player.detachViews(); video.visibility=View.GONE; video.layoutParams=LinearLayout.LayoutParams(-1,0) }
  val m=Media(vlc,entries[i].second); player.media=m; m.release(); player.play(); title.text=entries[i].first; play.text="Ⅱ" }
 private fun move(delta:Int) { if(entries.isNotEmpty()) start(if(index<0) 0 else (index+delta+entries.size)%entries.size) }
 override fun onDestroy() { player.stop(); player.detachViews(); player.release(); vlc.release(); super.onDestroy() }
}

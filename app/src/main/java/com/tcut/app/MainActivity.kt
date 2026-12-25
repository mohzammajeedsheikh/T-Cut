package com.tcut.app

import android.app.AlertDialog
import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaRecorder
import androidx.media3.common.audio.*
import android.content.ContentValues
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.graphics.Color
import android.net.Uri
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import android.util.TypedValue
import android.os.*
import android.provider.MediaStore
import android.text.*
import android.text.style.*
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.media3.common.*
import androidx.media3.effect.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.*
import androidx.media3.ui.PlayerView
import com.google.common.collect.ImmutableList
import java.io.File

class MainActivity : ComponentActivity() {
    private var player: ExoPlayer? = null
    private var transformer: Transformer? = null
    private data class Clip(val uri: Uri, val start: Long, val end: Long, val length: Long)
    private var clips = listOf<Clip>()
    private val history = ArrayDeque<List<Clip>>()
    private var timeline: LinearLayout? = null
    private val thumbs = mutableMapOf<String, Bitmap>()
    private var speed = 1f
    private var rotation = 0
    private var videoVolume = 1f
    private var musicVolume = 0.5f
    private var voiceVolume = 1f
    private var music: Uri? = null
    private var musicPlayer: ExoPlayer? = null
    private var voicePlayer: ExoPlayer? = null
    private var recorder: MediaRecorder? = null
    private var recordButton: Button? = null
    private var projectId = ""
    private var fade = false
    private val projects get() = File(filesDir, "projects")
    private val projectDir get() = File(projects, projectId).apply { mkdirs() }
    private val voice get() = File(projectDir, "voice.m4a")

    private val musicPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && player != null) {
            keep(uri)
            music = uri
            musicPlayer = extra(musicPlayer, uri, musicVolume).apply { repeatMode = Player.REPEAT_MODE_ONE }
            toast("Music added")
        }
    }
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) startRecording() else toast("Microphone permission is needed for voiceover")
    }
    private class Layer(var text: String, var from: Long, var to: Long, var size: Float,
                        var x: Float = 0f, var y: Float = 0f)
    private val layers = mutableListOf<Layer>()
    private val layerViews = mutableMapOf<Layer, TextView>()
    private var stage: FrameLayout? = null
    private var aspect = 9f / 16f
    private val ticker = Handler(Looper.getMainLooper())
    private var filter = 0
    private val filterNames = listOf("None", "B&W", "Invert", "Warm", "Cool")
    private var brightness = 0f
    private var contrast = 0f
    private var saturation = 0f
    private val handler = Handler(Looper.getMainLooper())
    private val cyan = Color.rgb(70, 215, 235)

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        val added = uris.mapNotNull { uri ->
            val length = meta(uri, MediaMetadataRetriever.METADATA_KEY_DURATION)
            if (length > 0) Clip(uri, 0, length, length) else null
        }
        if (added.isEmpty()) toast("Could not read the video")
        else if (player == null) {
            uris.forEach { keep(it) }
            resetState()
            projectId = System.currentTimeMillis().toString()
            openEditor()
            change(added)
        }
        else { uris.forEach { keep(it) }; change(clips + added) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this) {
            when {
                transformer != null -> toast("Export is still running")
                player != null -> showHome()
                else -> finish()
            }
        }
        showHome()
    }

    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(32, 32, 32, 32)
        setBackgroundColor(Color.rgb(18, 19, 22))
        fitsSystemWindows = true
    }

    private fun button(label: String, action: (Button) -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { action(this) }
    }

    private fun label(value: String, size: Float = 14f) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(Color.WHITE)
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        views.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
    }

    private fun showHome() {
        save()
        release()
        clips = emptyList(); history.clear(); thumbs.clear(); timeline = null
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val saved = projects.listFiles().orEmpty().map { File(it, "project.json") }
            .filter { it.exists() }.sortedByDescending { it.lastModified() }
        saved.forEach { file ->
            val json = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return@forEach
            val first = json.getJSONArray("clips").getJSONObject(0)
            val image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            loadThumb(image, Uri.parse(first.getString("uri")), first.getLong("start"))
            val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(Date(file.lastModified()))
            val entry = LinearLayout(this).apply {
                setPadding(0, 12, 0, 12)
                addView(image, LinearLayout.LayoutParams(220, 160))
                addView(label("  $date\n  ${json.getJSONArray("clips").length()} clip(s)"))
                setOnClickListener { load(file.parentFile!!.name) }
                setOnLongClickListener {
                    AlertDialog.Builder(this@MainActivity).setMessage("Delete this project?")
                        .setPositiveButton("Delete") { _, _ ->
                            file.parentFile?.deleteRecursively()
                            showHome()
                        }.setNegativeButton("Cancel", null).show()
                    true
                }
            }
            list.addView(entry)
        }
        setContentView(column().apply {
            addView(label("T Cut", 28f))
            addView(button("+  New Project") { picker.launch(arrayOf("video/*")) }.apply {
                textSize = 20f
                setBackgroundColor(cyan)
                setTextColor(Color.BLACK)
            }, LinearLayout.LayoutParams(-1, 300).apply { topMargin = 40; bottomMargin = 40 })
            addView(label("Recent projects (hold to delete)", 18f))
            addView(ScrollView(this@MainActivity).apply { addView(list) })
        })
    }

    private fun resetState() {
        speed = 1f; rotation = 0; videoVolume = 1f; musicVolume = 0.5f; voiceVolume = 1f
        filter = 0; brightness = 0f; contrast = 0f; saturation = 0f; fade = false
        layers.clear(); layerViews.clear(); music = null
    }

    private fun keep(uri: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun save() {
        if (clips.isEmpty()) return
        val json = JSONObject()
            .put("speed", speed).put("rotation", rotation).put("fade", fade)
            .put("videoVolume", videoVolume).put("musicVolume", musicVolume).put("voiceVolume", voiceVolume)
            .put("filter", filter).put("brightness", brightness)
            .put("contrast", contrast).put("saturation", saturation)
            .put("music", music?.toString() ?: "")
            .put("clips", JSONArray(clips.map {
                JSONObject().put("uri", it.uri.toString()).put("start", it.start)
                    .put("end", it.end).put("length", it.length)
            }))
            .put("layers", JSONArray(layers.map {
                JSONObject().put("text", it.text).put("from", it.from).put("to", it.to)
                    .put("size", it.size).put("x", it.x).put("y", it.y)
            }))
        runCatching { File(projectDir, "project.json").writeText(json.toString()) }
    }

    private fun load(id: String) {
        val json = runCatching { JSONObject(File(projects, "$id/project.json").readText()) }.getOrNull()
            ?: return toast("Could not open this project")
        val array = json.getJSONArray("clips")
        val loaded = (0 until array.length()).map {
            val c = array.getJSONObject(it)
            Clip(Uri.parse(c.getString("uri")), c.getLong("start"), c.getLong("end"), c.getLong("length"))
        }
        if (loaded.any { meta(it.uri, MediaMetadataRetriever.METADATA_KEY_DURATION) == 0L }) {
            return toast("A video in this project was moved or deleted")
        }
        resetState()
        projectId = id
        fun number(key: String) = json.getDouble(key).toFloat()
        speed = number("speed"); rotation = json.getInt("rotation"); fade = json.getBoolean("fade")
        videoVolume = number("videoVolume"); musicVolume = number("musicVolume")
        voiceVolume = number("voiceVolume"); filter = json.getInt("filter")
        brightness = number("brightness"); contrast = number("contrast"); saturation = number("saturation")
        openEditor()
        change(loaded)
        json.getString("music").takeIf { it.isNotEmpty() }?.let {
            music = Uri.parse(it)
            musicPlayer = extra(musicPlayer, Uri.parse(it), musicVolume)
                .apply { repeatMode = Player.REPEAT_MODE_ONE }
        }
        if (voice.exists()) voicePlayer = extra(voicePlayer, Uri.fromFile(voice), voiceVolume)
        val texts = json.getJSONArray("layers")
        for (i in 0 until texts.length()) {
            val t = texts.getJSONObject(i)
            attach(Layer(t.getString("text"), t.getLong("from"), t.getLong("to"),
                t.getDouble("size").toFloat(), t.getDouble("x").toFloat(), t.getDouble("y").toFloat()))
        }
    }

    private fun openEditor() {
        val p = ExoPlayer.Builder(this).build()
        player = p
        p.setPlaybackSpeed(speed)
        p.volume = videoVolume
        val preview = PlayerView(this).apply { player = p }
        val strip = LinearLayout(this)
        timeline = strip
        p.addListener(object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) = highlight()
            override fun onIsPlayingChanged(isPlaying: Boolean) = syncAudio(isPlaying)
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) stopRecording()
            }
            override fun onPlayerError(error: PlaybackException) = toast("Cannot play this video")
        })

        val tools = LinearLayout(this)
        listOf(
            button("Split") { split() },
            button("Start here") { trim(true) },
            button("End here") { trim(false) },
            button("Delete") { delete() },
            button("◀ Move") { move(-1) },
            button("Move ▶") { move(1) },
            button("Undo") { undo() },
            button("+ Add") { picker.launch(arrayOf("video/*")) },
            button("Speed ${speed}x") {
                speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; 2f -> 0.5f; else -> 1f }
                p.setPlaybackSpeed(speed)
                it.text = "Speed ${speed}x"
            },
            button("Audio") { audioDialog() },
            button("Record voice") {
                if (recorder != null) stopRecording()
                else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRecording()
                else micPermission.launch(Manifest.permission.RECORD_AUDIO)
            }.also { recordButton = it },
            button("+ Text") { askText("") { addLayer(it, 0.08f) } },
            button("+ Sticker") { stickerDialog() },
            button("Filters") { lookDialog() },
            button(if (fade) "Fade on" else "Fade off") {
                fade = !fade
                it.text = if (fade) "Fade on" else "Fade off"
            },
            button("Rotate $rotation°") {
                rotation = (rotation + 90) % 360
                it.text = "Rotate $rotation°"
                updateAspect()
            }
        ).forEach { tools.addView(it) }

        val export = button("Export") { b ->
            val sizes = intArrayOf(480, 720, 1080)
            AlertDialog.Builder(this).setTitle("Export quality")
                .setItems(arrayOf("480p (small)", "720p", "1080p (best)")) { _, i -> export(b, sizes[i]) }
                .show()
        }.apply {
            setBackgroundColor(cyan)
            setTextColor(Color.BLACK)
        }
        ticker.removeCallbacksAndMessages(null)
        ticker.post { tick() }
        setContentView(column().apply {
            addView(row(button("← Projects") {
                if (transformer == null) showHome() else toast("Export is still running")
            }, export))
            val top = FrameLayout(this@MainActivity)
            val area = FrameLayout(this@MainActivity)
            stage = area
            top.addView(preview, FrameLayout.LayoutParams(-1, -1))
            top.addView(area, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            addView(top, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(HorizontalScrollView(this@MainActivity).apply { addView(strip) })
            addView(HorizontalScrollView(this@MainActivity).apply { addView(tools) })
        })
    }

    private fun extra(old: ExoPlayer?, uri: Uri, level: Float): ExoPlayer {
        old?.release()
        return ExoPlayer.Builder(this).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            volume = level
            prepare()
        }
    }

    private fun syncAudio(playing: Boolean) {
        val p = player ?: return
        val before = clips.take(p.currentMediaItemIndex).sumOf { it.end - it.start }
        val at = ((before + p.currentPosition) / speed).toLong()
        listOfNotNull(musicPlayer, voicePlayer).forEach {
            if (playing) {
                val length = it.duration
                it.seekTo(if (it === musicPlayer && length > 0) at % length else at)
                it.play()
            } else it.pause()
        }
    }

    private fun startRecording() {
        val p = player ?: return
        if (transformer != null) return
        p.pause()
        voicePlayer?.release(); voicePlayer = null
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        val started = runCatching {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44100)
            r.setAudioEncodingBitRate(128000)
            r.setOutputFile(voice.absolutePath)
            r.prepare()
            r.start()
        }.isSuccess
        if (!started) { r.release(); return toast("Could not start recording") }
        recorder = r
        recordButton?.text = "■ Stop"
        // mute preview so the mic does not pick it up
        p.volume = 0f
        musicPlayer?.volume = 0f
        p.seekTo(0, 0)
        p.play()
    }

    private fun stopRecording() {
        val r = recorder ?: return
        recorder = null
        val ok = runCatching { r.stop() }.isSuccess
        r.release()
        recordButton?.text = "Record voice"
        player?.pause()
        player?.volume = videoVolume
        musicPlayer?.volume = musicVolume
        if (ok) voicePlayer = extra(voicePlayer, Uri.fromFile(voice), voiceVolume)
        else voice.delete()
    }

    private fun audioDialog() {
        stopRecording()
        player?.pause()
        val box = column()
        fun slider(name: String, value: Float, set: (Float) -> Unit) {
            box.addView(label(name))
            box.addView(SeekBar(this).apply {
                max = 100
                progress = (value * 100).toInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b: SeekBar, v: Int, user: Boolean) = set(v / 100f)
                    override fun onStartTrackingTouch(b: SeekBar) {}
                    override fun onStopTrackingTouch(b: SeekBar) {}
                })
            })
        }
        slider("Video sound", videoVolume) { videoVolume = it; player?.volume = it }
        slider("Music", musicVolume) { musicVolume = it; musicPlayer?.volume = it }
        slider("Voiceover", voiceVolume) { voiceVolume = it; voicePlayer?.volume = it }
        box.addView(button("Choose music") { musicPicker.launch(arrayOf("audio/*")) })
        box.addView(button("Remove music") {
            music = null
            musicPlayer?.release(); musicPlayer = null
        })
        box.addView(button("Remove voiceover") {
            voicePlayer?.release(); voicePlayer = null
            voice.delete()
        })
        AlertDialog.Builder(this).setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Done", null).show()
    }

    private fun processors(level: Float): List<AudioProcessor> = listOf(
        SonicAudioProcessor().apply { setOutputSampleRateHz(44100) },
        ChannelMixingAudioProcessor().apply {
            for (n in 1..2) putChannelMixingMatrix(ChannelMixingMatrix.create(n, 2).scaleBy(level))
        })

    private fun track(uri: Uri, level: Float, limit: Long, loop: Boolean): EditedMediaItemSequence {
        val clip = MediaItem.ClippingConfiguration.Builder()
        if (limit > 0) clip.setEndPositionMs(limit)
        val media = MediaItem.Builder().setUri(uri).setClippingConfiguration(clip.build()).build()
        val edited = EditedMediaItem.Builder(media)
            .setRemoveVideo(true)
            .setEffects(Effects(processors(level), emptyList()))
            .build()
        return EditedMediaItemSequence(listOf(edited), loop)
    }

    private fun now(): Long {
        val p = player ?: return 0
        val before = clips.take(p.currentMediaItemIndex).sumOf { it.end - it.start }
        return ((before + p.currentPosition) / speed).toLong()
    }

    private fun updateAspect() {
        if (clips.isEmpty()) return
        val size = outputSize()
        aspect = size.first.toFloat() / size.second
    }

    // Keeps the text area matched to the video frame and shows layers at their times
    private fun tick() {
        val area = stage ?: return
        val parent = area.parent as? View ?: return
        if (parent.width > 0 && parent.height > 0) {
            val w = minOf(parent.width.toFloat(), parent.height * aspect).toInt()
            val h = (w / aspect).toInt()
            if (area.layoutParams.width != w || area.layoutParams.height != h) {
                area.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
            }
            val time = now()
            layers.forEach { layer ->
                val view = layerViews[layer] ?: return@forEach
                view.visibility = if (time >= layer.from && time < layer.to) View.VISIBLE else View.INVISIBLE
                view.setTextSize(TypedValue.COMPLEX_UNIT_PX, layer.size * w)
                view.translationX = (layer.x + 1) / 2 * w - view.width / 2f
                view.translationY = (1 - layer.y) / 2 * h - view.height / 2f
            }
        }
        ticker.postDelayed({ tick() }, 100)
    }

    private fun addLayer(value: String, size: Float) {
        if (layers.size >= 10) return toast("Limit of 10 texts and stickers")
        player?.pause()
        val from = now()
        attach(Layer(value, from, from + 3000, size))
        toast("Shows for 3 seconds. Drag to move, tap to edit")
    }

    private fun attach(layer: Layer) {
        val area = stage ?: return
        val view = label(layer.text).apply { setShadowLayer(6f, 2f, 2f, Color.BLACK) }
        var lastX = 0f
        var lastY = 0f
        var moved = 0f
        view.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_MOVE) {
                val dx = e.rawX - lastX
                val dy = e.rawY - lastY
                moved += Math.abs(dx) + Math.abs(dy)
                layer.x = (layer.x + 2 * dx / area.width).coerceIn(-1f, 1f)
                layer.y = (layer.y - 2 * dy / area.height).coerceIn(-1f, 1f)
            }
            if (e.actionMasked == MotionEvent.ACTION_DOWN) moved = 0f
            if (e.actionMasked == MotionEvent.ACTION_UP && moved < 20) layerDialog(layer)
            lastX = e.rawX
            lastY = e.rawY
            true
        }
        layers.add(layer)
        layerViews[layer] = view
        area.addView(view, FrameLayout.LayoutParams(-2, -2))
    }

    private fun askText(old: String, done: (String) -> Unit) {
        val input = EditText(this).apply { setText(old) }
        AlertDialog.Builder(this).setTitle("Text").setView(input)
            .setPositiveButton("OK") { _, _ ->
                val value = input.text.toString()
                if (value.isNotBlank()) done(value)
            }.setNegativeButton("Cancel", null).show()
    }

    private fun stickerDialog() {
        val stickers = arrayOf("😀", "😂", "😍", "🔥", "❤️", "👍", "🎉", "⭐", "🌹", "➡️")
        AlertDialog.Builder(this).setItems(stickers) { _, i -> addLayer(stickers[i], 0.15f) }.show()
    }

    private fun layerDialog(layer: Layer) {
        player?.pause()
        val options = arrayOf("Edit text", "Start here", "End here", "Bigger", "Smaller", "Delete")
        AlertDialog.Builder(this).setItems(options) { _, i ->
            when (i) {
                0 -> askText(layer.text) { layer.text = it; layerViews[layer]?.text = it }
                1 -> { layer.from = now(); if (layer.to <= layer.from) layer.to = layer.from + 3000 }
                2 -> if (now() > layer.from) { layer.to = now() } else { toast("Move past the start first") }
                3 -> layer.size = (layer.size * 1.25f).coerceAtMost(0.4f)
                4 -> layer.size = (layer.size / 1.25f).coerceAtLeast(0.03f)
                else -> {
                    layers.remove(layer)
                    layerViews.remove(layer)?.let { stage?.removeView(it) }
                }
            }
        }.show()
    }

    private fun lookDialog() {
        val box = column()
        box.addView(button("Filter: ${filterNames[filter]}") {
            filter = (filter + 1) % filterNames.size
            it.text = "Filter: ${filterNames[filter]}"
        })
        fun slider(name: String, value: Float, set: (Float) -> Unit) {
            box.addView(label(name))
            box.addView(SeekBar(this).apply {
                max = 100
                progress = (value * 100).toInt() + 50
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b: SeekBar, v: Int, user: Boolean) = set((v - 50) / 100f)
                    override fun onStartTrackingTouch(b: SeekBar) {}
                    override fun onStopTrackingTouch(b: SeekBar) {}
                })
            })
        }
        slider("Brightness", brightness) { brightness = it }
        slider("Contrast", contrast) { contrast = it }
        slider("Saturation", saturation) { saturation = it }
        box.addView(label("Filters and adjustments show after export."))
        AlertDialog.Builder(this).setView(box).setPositiveButton("Done", null).show()
    }

    private fun lookEffects(): List<Effect> {
        val list = mutableListOf<Effect>()
        when (filter) {
            1 -> list += RgbFilter.createGrayscaleFilter()
            2 -> list += RgbFilter.createInvertedFilter()
            3 -> list += RgbAdjustment.Builder().setRedScale(1.15f).setBlueScale(0.85f).build()
            4 -> list += RgbAdjustment.Builder().setRedScale(0.85f).setBlueScale(1.15f).build()
        }
        if (brightness != 0f) list += Brightness(brightness)
        if (contrast != 0f) list += Contrast(contrast)
        if (saturation != 0f) list += HslAdjustment.Builder().adjustSaturation(saturation * 200).build()
        return list
    }

    // offset is where this clip begins on the output timeline
    private fun overlay(layer: Layer, offset: Long, width: Int): TextureOverlay {
        val shown = SpannableString(layer.text).apply {
            setSpan(ForegroundColorSpan(Color.WHITE), 0, length, 0)
            setSpan(AbsoluteSizeSpan((layer.size * width).toInt()), 0, length, 0)
        }
        val hidden = SpannableString(" ")
        val position = OverlaySettings.Builder().setBackgroundFrameAnchor(layer.x, layer.y).build()
        return object : TextOverlay() {
            var base = -1L
            override fun getText(presentationTimeUs: Long): SpannableString {
                if (base < 0) base = presentationTimeUs
                val time = offset + (presentationTimeUs - base) / 1000
                return if (time >= layer.from && time < layer.to) shown else hidden
            }
            override fun getOverlaySettings(presentationTimeUs: Long) = position
        }
    }

    // Fade through black between clips
    private fun fadeEffect(length: Long, fadeIn: Boolean, fadeOut: Boolean) = object : RgbMatrix {
        var base = -1L
        override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray {
            if (base < 0) base = presentationTimeUs
            val time = (presentationTimeUs - base) / 1000
            var level = 1f
            if (fadeIn) level = minOf(level, time / 300f)
            if (fadeOut) level = minOf(level, (length - time) / 300f)
            level = level.coerceIn(0f, 1f)
            return floatArrayOf(level, 0f, 0f, 0f, 0f, level, 0f, 0f, 0f, 0f, level, 0f, 0f, 0f, 0f, 1f)
        }
    }

    private fun item(c: Clip) = MediaItem.Builder()
        .setUri(c.uri)
        .setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(c.start)
                .setEndPositionMs(c.end)
                .build()
        ).build()

    private fun change(next: List<Clip>, select: Int = player?.currentMediaItemIndex ?: 0, remember: Boolean = true) {
        if (transformer != null) return
        if (remember && clips.isNotEmpty()) history.addLast(clips)
        clips = next
        player?.run {
            pause()
            setMediaItems(next.map { item(it) }, select.coerceIn(0, next.lastIndex), 0)
            prepare()
        }
        drawTimeline()
        updateAspect()
    }

    private fun split() {
        val p = player ?: return
        val i = p.currentMediaItemIndex
        val c = clips.getOrNull(i) ?: return
        val at = c.start + p.currentPosition
        if (at - c.start < 300 || c.end - at < 300) return toast("Move further from the clip edge")
        change(clips.toMutableList().apply {
            set(i, c.copy(end = at))
            add(i + 1, c.copy(start = at))
        }, i + 1)
    }

    private fun trim(isStart: Boolean) {
        val p = player ?: return
        val i = p.currentMediaItemIndex
        val c = clips.getOrNull(i) ?: return
        val at = c.start + p.currentPosition
        val next = if (isStart) c.copy(start = at) else c.copy(end = at)
        if (next.end - next.start < 300) return toast("The clip would be too short")
        change(clips.toMutableList().apply { set(i, next) })
    }

    private fun delete() {
        val i = player?.currentMediaItemIndex ?: return
        if (clips.size < 2) return toast("Keep at least one clip")
        change(clips.filterIndexed { n, _ -> n != i })
    }

    private fun move(step: Int) {
        val i = player?.currentMediaItemIndex ?: return
        val j = i + step
        if (j !in clips.indices) return
        change(clips.toMutableList().apply { add(j, removeAt(i)) }, j)
    }

    private fun undo() {
        if (transformer != null) return
        val previous = history.removeLastOrNull() ?: return toast("Nothing to undo")
        change(previous, remember = false)
    }

    private fun drawTimeline() {
        val strip = timeline ?: return
        strip.removeAllViews()
        clips.forEachIndexed { i, c ->
            val image = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setPadding(6, 6, 6, 6)
            }
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(image, LinearLayout.LayoutParams(-1, 130))
                addView(label(clock(c.end - c.start), 12f))
                setOnClickListener {
                    player?.seekTo(i, 0)
                    highlight()
                }
            }
            val width = ((c.end - c.start) / 40).toInt().coerceIn(160, 600)
            strip.addView(cell, LinearLayout.LayoutParams(width, -2))
            loadThumb(image, c.uri, c.start)
        }
        highlight()
    }

    private fun loadThumb(image: ImageView, uri: Uri, at: Long) {
        val key = "$uri@$at"
        val cached = thumbs[key]
        if (cached != null) return image.setImageBitmap(cached)
        Thread {
            val frame = runCatching {
                MediaMetadataRetriever().use {
                    it.setDataSource(this, uri)
                    it.getScaledFrameAtTime(at * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 240, 240)
                }
            }.getOrNull() ?: return@Thread
            runOnUiThread { thumbs[key] = frame; image.setImageBitmap(frame) }
        }.start()
    }

    private fun highlight() {
        val strip = timeline ?: return
        for (i in 0 until strip.childCount) {
            strip.getChildAt(i).setBackgroundColor(
                if (i == player?.currentMediaItemIndex) cyan else Color.DKGRAY)
        }
    }

    private fun meta(uri: Uri, key: Int): Long = runCatching {
        MediaMetadataRetriever().use {
            it.setDataSource(this, uri)
            it.extractMetadata(key)?.toLong() ?: 0L
        }
    }.getOrDefault(0L)

    // Output size follows the first clip, with the short side capped at 1080
    private fun outputSize(cap: Int = 1080): Pair<Int, Int> {
        val uri = clips.first().uri
        var w = meta(uri, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
        var h = meta(uri, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
        if (w <= 0 || h <= 0) { w = 1280; h = 720 }
        val turns = meta(uri, MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION).toInt() + rotation
        if (turns % 180 != 0) w = h.also { h = w }
        val scale = minOf(1f, cap.toFloat() / minOf(w, h))
        return Pair((w * scale).toInt() / 2 * 2, (h * scale).toInt() / 2 * 2)
    }

    private fun export(button: Button, cap: Int) {
        if (transformer != null || clips.isEmpty()) return
        stopRecording()
        player?.pause()

        val size = outputSize(cap)
        var offset = 0L
        val items = clips.mapIndexed { index, clip ->
            val video = mutableListOf<Effect>()
            val audio = mutableListOf<androidx.media3.common.audio.AudioProcessor>()
            if (speed != 1f) {
                video += SpeedChangeEffect(speed)
                audio += androidx.media3.common.audio.SonicAudioProcessor().apply { setSpeed(speed) }
            }
            if (rotation != 0) {
                // UI rotates clockwise, Media3 counter-clockwise
                video += ScaleAndRotateTransformation.Builder()
                    .setRotationDegrees(360f - rotation).build()
            }
            video += Presentation.createForWidthAndHeight(size.first, size.second, Presentation.LAYOUT_SCALE_TO_FIT)
            video += lookEffects()
            val length = ((clip.end - clip.start) / speed).toLong()
            if (fade) video += fadeEffect(length, index > 0, index < clips.lastIndex)
            if (layers.isNotEmpty()) {
                video += OverlayEffect(ImmutableList.copyOf(layers.map { overlay(it, offset, size.first) }))
            }
            offset += ((clip.end - clip.start) / speed).toLong()
    EditedMediaItem.Builder(item(clip))
                .setRemoveAudio(videoVolume == 0f)
                .setEffects(Effects(audio + processors(videoVolume), video))
                .build()
        }
        val tracks = mutableListOf(EditedMediaItemSequence(items))
        music?.let { tracks += track(it, musicVolume, 0, true) }
        if (voice.exists()) {
            val total = (clips.sumOf { it.end - it.start } / speed).toLong()
            val length = meta(Uri.fromFile(voice), MediaMetadataRetriever.METADATA_KEY_DURATION)
            tracks += track(Uri.fromFile(voice), voiceVolume, minOf(total, length), false)
        }
        val composition = Composition.Builder(tracks)
            .experimentalSetForceAudioTrack(videoVolume == 0f || tracks.size > 1)
            .build()
        val temp = File(cacheDir, "export.mp4").apply { delete() }

        fun finished(message: String) {
            transformer = null
            handler.removeCallbacksAndMessages(null)
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            button.text = "Export"
            button.isEnabled = true
            toast(message)
        }

        val t = Transformer.Builder(this)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, result: ExportResult) {
                    button.text = "Saving…"
                    Thread {
                        val saved = runCatching { saveToGallery(temp) }.isSuccess
                        runOnUiThread {
                            finished(if (saved) "Saved in Movies/TCut" else "Could not save the video")
                        }
                    }.start()
                }
                override fun onError(composition: Composition, result: ExportResult, e: ExportException) {
                    finished("Export failed: ${e.errorCodeName}")
                }
            }).build()
        transformer = t
        button.isEnabled = false
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        t.start(composition, temp.absolutePath)

        val progress = ProgressHolder()
        handler.post(object : Runnable {
            override fun run() {
                val state = t.getProgress(progress)
                if (state == Transformer.PROGRESS_STATE_NOT_STARTED) return
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    button.text = "Exporting ${progress.progress}%"
                }
                handler.postDelayed(this, 500)
            }
        })
    }

    private fun saveToGallery(file: File) {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "TCut_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/TCut")
        }
        val target = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
        contentResolver.openOutputStream(target)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        file.delete()
    }

    private fun clock(ms: Long) = "%d:%04.1f".format(ms / 60000, (ms % 60000) / 1000.0)

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun release() {
        stopRecording()
        musicPlayer?.release(); musicPlayer = null
        voicePlayer?.release(); voicePlayer = null
        music = null
        ticker.removeCallbacksAndMessages(null)
        stage = null
        player?.release()
        player = null
    }

    override fun onStop() {
        super.onStop()
        stopRecording()
        save()
        player?.pause()
    }

    override fun onDestroy() {
        transformer?.cancel()
        handler.removeCallbacksAndMessages(null)
        release()
        super.onDestroy()
    }
}

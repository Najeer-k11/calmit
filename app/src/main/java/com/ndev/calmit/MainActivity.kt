package com.ndev.calmit

import android.Manifest
import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.ndev.calmit.databinding.ActivityMainBinding
import com.ndev.calmit.databinding.NudgeBinding
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private enum class Tab { SONGS, VISUAL, TONE }

    private lateinit var ui: ActivityMainBinding
    private lateinit var panels: List<GlassPanel>
    private val covers by lazy { Covers(this, lifecycleScope) }
    private val adapter by lazy { SongAdapter(covers, ::play, ::openTone) }
    private val header = HeaderAdapter()
    private var searching = false

    private var songs = emptyList<Song>()
    private var queued: List<Song>? = null
    private var tab = Tab.SONGS
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var lastProgressAt = 0L
    private var seeking = false
    private var miniCoverId = -1L

    private var toneSong: Song? = null
    private var toneType = ToneType.RINGTONE
    private var readJob: Job? = null
    private var previewing = false
    private var waitingToSet: Pair<Uri, ToneType>? = null
    private var restoreToneId = -1L

    private val audioPermission =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) loadSongs()
        // After repeated refusals Android stops asking, so the only way left is the settings page.
        else if (!shouldShowRequestPermissionRationale(audioPermission)) startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
        )
    }

    private val onBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = when {
            ui.sheet.isOpen -> ui.sheet.close()
            tab == Tab.SONGS -> setSearching(false)
            else -> show(Tab.SONGS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        onBackPressedDispatcher.addCallback(this, onBack)

        panels = listOf(ui.searchPanel, ui.miniPanel, ui.stylePanel, ui.playerPanel, ui.tonePanel, ui.navPanel, ui.sheetPanel)
        panels.forEach { it.backdrop = ui.backdrop }
        ui.sheetPanel.backdrop = ui.page
        ui.sheet.dim = ui.dim
        ui.sheet.onMoving = ui.visualizer::wake
        ui.sheet.onDismissed = {
            ui.page.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            updateBack()
        }
        ui.sheetNo.setOnClickListener { ui.sheet.close() }
        ui.visualizer.onFrame = ::onFrame

        ui.songList.layoutManager = LinearLayoutManager(this)
        ui.songList.adapter = ConcatAdapter(header, adapter)
        ui.songList.itemAnimator = null
        ui.miniCover.clipToOutline = true
        ui.songList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(list: RecyclerView, dx: Int, dy: Int) = ui.visualizer.wake()
        })
        ui.bar.onMoving = ui.visualizer::wake
        ui.search.doAfterTextChanged { filter() }
        ui.searchButton.setOnClickListener { setSearching(!searching) }
        ui.messageButton.setOnClickListener { askPermission.launch(audioPermission) }

        setUpInsets()
        setUpPlayer()
        setUpTone()
        ui.tabs.children.forEachIndexed { i, view -> view.setOnClickListener { show(Tab.entries[i]) } }

        listOf(ui.sheetYes, ui.sheetNo, ui.searchButton, ui.cut, ui.miniPlay, ui.miniNext, ui.previous, ui.playPause, ui.next, ui.preview, ui.save, ui.messageButton)
            .plus(ui.styles.children).plus(ui.types.children)
            .forEach(LiquidTouch::attach)

        restoreToneId = savedInstanceState?.getLong(KEY_TONE, -1L) ?: -1L
        show(Tab.entries[savedInstanceState?.getInt(KEY_TAB) ?: 0])
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        ui.visualizer.wake()
        return super.dispatchTouchEvent(event)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TAB, tab.ordinal)
        outState.putLong(KEY_TONE, toneSong?.id ?: -1L)
    }

    override fun onStart() {
        super.onStart()
        ui.visualizer.start()
        val future = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java)))
            .buildAsync()
        controllerFuture = future
        future.addListener({
            if (controllerFuture !== future || future.isCancelled) return@addListener
            controller = runCatching { future.get() }.getOrNull()?.also { it.addListener(playerListener) }
            updatePlayer()
        }, ContextCompat.getMainExecutor(this))
        loadSongs()
    }

    override fun onResume() {
        super.onResume()
        val forced = if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            intent.getStringExtra("glass")?.let { GlassPanel.Mode.valueOf(it) } else null
        panels.forEach { panel ->
            panel.forced = forced
            panel.refresh()
        }
        waitingToSet?.let { (uri, type) ->
            waitingToSet = null
            if (Settings.System.canWrite(this)) setTone(uri, type)
        }
    }

    override fun onStop() {
        stopPreview()
        ui.visualizer.stop()
        controller?.removeListener(playerListener)
        controller = null
        controllerFuture?.let(MediaController::releaseFuture)
        controllerFuture = null
        super.onStop()
    }

    // ---- Layout ----

    private fun setUpInsets() {
        val density = resources.displayMetrics.density
        ViewCompat.setOnApplyWindowInsetsListener(ui.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val navGap = maxOf(bars.bottom, (12 * density).toInt())
            val navTop = navGap + (54 * density).toInt()
            ui.bar.updateLayoutParams<ViewGroup.MarginLayoutParams> { bottomMargin = navGap - ui.bar.paddingBottom }
            for (page in listOf(ui.songsPage, ui.visualPage, ui.tonePage)) {
                page.updatePadding(top = bars.top, bottom = navTop)
            }
            ui.songList.updatePadding(
                top = bars.top + (10 * density).toInt(), bottom = navTop + (84 * density).toInt()
            )
            ui.sheetPanel.updateLayoutParams<ViewGroup.MarginLayoutParams> { bottomMargin = navGap }
            ui.fadeTop.updateLayoutParams { height = bars.top + (16 * density).toInt() }
            ui.fadeBottom.updateLayoutParams { height = navTop + (70 * density).toInt() }
            insets
        }
    }

    private fun show(next: Tab) {
        if (next != Tab.TONE) stopPreview()
        // Without a chosen song, start with the one that is playing.
        else if (toneSong == null) currentSong()?.let(::setToneSong)
        if (next != Tab.SONGS) {
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(ui.root.windowToken, 0)
            ui.search.clearFocus()
        }
        tab = next
        for (view in listOf(ui.songList, ui.fadeTop, ui.fadeBottom)) view.isVisible = next == Tab.SONGS
        ui.songsPage.isVisible = next == Tab.SONGS
        ui.visualPage.isVisible = next == Tab.VISUAL
        ui.tonePage.isVisible = next == Tab.TONE
        ui.visualizer.detail = when (next) {
            Tab.SONGS -> 0f
            Tab.TONE -> VisualizerView.QUIET
            Tab.VISUAL -> 1f
        }
        updateBack()
        ui.bar.select(next.ordinal, animate = true)
        ui.visualizer.wake()
    }

    private fun onFrame() {
        panels.forEach(GlassPanel::backdropChanged)
        if (readJob?.isActive == true) {
            ui.waveform.invalidate()
            ui.visualizer.wake()
        }
        val player = controller ?: return
        if (previewing) {
            val position = player.currentPosition
            val otherSong = player.currentMediaItem?.mediaId != toneSong?.id?.toString()
            if (!player.playWhenReady || otherSong || position >= ui.waveform.endMs) stopPreview()
            else ui.waveform.playheadMs = position
        }
        val now = System.currentTimeMillis()
        if (tab == Tab.VISUAL && now - lastProgressAt > 200) {
            lastProgressAt = now
            updateProgress()
        }
    }

    // ---- Songs ----

    private fun loadSongs() {
        if (ContextCompat.checkSelfPermission(this, audioPermission) != PackageManager.PERMISSION_GRANTED) {
            showMessage(getString(R.string.permission_text), withButton = true)
            return
        }
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { Song.loadAll(this@MainActivity) }
            if (loaded != songs) songs = loaded
            filter()
            updatePlayer()
            songs.firstOrNull { it.id == restoreToneId }?.let(::setToneSong)
            restoreToneId = -1L
        }
    }

    private fun updateBack() {
        onBack.isEnabled = ui.sheet.isOpen || searching || tab != Tab.SONGS
    }

    private fun currentSong(): Song? {
        val id = controller?.currentMediaItem?.mediaId?.toLongOrNull()
        return songs.firstOrNull { it.id == id }
    }

    /** The round search button grows into a search bar, and shrinks back. */
    private fun setSearching(open: Boolean) {
        if (open == searching) return
        searching = open
        header.hidden = open
        updateBack()
        ui.searchButton.setImageResource(if (open) R.drawable.ic_close else R.drawable.ic_search)
        ui.searchButton.contentDescription = getString(if (open) R.string.close_search else R.string.search_hint)
        ui.search.visibility = if (open) View.VISIBLE else View.INVISIBLE
        val keyboard = getSystemService(InputMethodManager::class.java)
        if (open) {
            ui.songList.scrollToPosition(0)
        } else {
            keyboard.hideSoftInputFromWindow(ui.root.windowToken, 0)
            ui.search.text.clear()
            ui.search.clearFocus()
        }
        val small = ui.searchPanel.height
        val full = ui.songsPage.width - (32 * resources.displayMetrics.density).toInt()
        ValueAnimator.ofInt(ui.searchPanel.width, if (open) full else small).apply {
            duration = 320
            interpolator = DecelerateInterpolator(2f)
            addUpdateListener {
                ui.searchPanel.updateLayoutParams { width = it.animatedValue as Int }
                // The text field has no width at first, and cannot take focus until it does.
                if (searching && !ui.search.isFocused && ui.search.width > 0 && ui.search.requestFocus()) {
                    keyboard.showSoftInput(ui.search, 0)
                }
            }
            start()
        }
        ui.visualizer.wake()
    }

    private fun filter() {
        val words = ui.search.text.toString().trim()
        val shown = if (words.isEmpty()) songs else songs.filter {
            it.title.contains(words, ignoreCase = true) || it.artist.contains(words, ignoreCase = true)
        }
        adapter.show(shown)
        header.count = songs.size
        ui.visualizer.wake()
        when {
            shown.isNotEmpty() -> ui.message.isVisible = false
            songs.isNotEmpty() -> showMessage(getString(R.string.no_matches), withButton = false)
            ContextCompat.checkSelfPermission(this, audioPermission) == PackageManager.PERMISSION_GRANTED ->
                showMessage(getString(R.string.no_songs), withButton = false)
        }
    }

    private fun showMessage(text: String, withButton: Boolean) {
        ui.message.isVisible = true
        ui.messageText.text = text
        ui.messageButton.isVisible = withButton
    }

    // ---- Playing ----

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = updatePlayer()
        override fun onPlayerError(error: PlaybackException) = toast(R.string.play_failed)
    }

    private fun setUpPlayer() {
        val toggle = View.OnClickListener {
            controller?.run {
                if (playWhenReady && playbackState != Player.STATE_ENDED) pause()
                else {
                    if (playbackState == Player.STATE_ENDED) seekToDefaultPosition(0)
                    prepare()
                    play()
                }
            }
        }
        ui.playPause.setOnClickListener(toggle)
        ui.miniPlay.setOnClickListener(toggle)
        ui.miniTitle.setOnClickListener { show(Tab.VISUAL) }
        ui.miniCover.setOnClickListener { show(Tab.VISUAL) }
        ui.cut.setOnClickListener { currentSong()?.let(::openTone) }
        ui.next.setOnClickListener { controller?.seekToNext() }
        ui.miniNext.setOnClickListener { controller?.seekToNext() }
        ui.previous.setOnClickListener { controller?.seekToPrevious() }
        ui.styles.children.forEachIndexed { i, view ->
            view.isSelected = i == 0
            view.setOnClickListener {
                ui.visualizer.style = VisualizerView.Style.entries[i]
                ui.styles.children.forEach { it.isSelected = it === view }
            }
        }
        ui.seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                val length = controller?.duration ?: return
                if (fromUser && length > 0) ui.timeNow.text = formatTime(length * progress / bar.max)
            }
            override fun onStartTrackingTouch(bar: SeekBar) { seeking = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                seeking = false
                controller?.run { if (duration > 0) seekTo(duration * bar.progress / bar.max) }
            }
        })
    }

    private fun play(song: Song) {
        startAt(song, 0)
        show(Tab.VISUAL)
    }

    private fun startAt(song: Song, positionMs: Long) {
        val player = controller ?: return
        val index = songs.indexOf(song)
        if (index < 0) return
        if (queued !== songs || player.mediaItemCount != songs.size) {
            player.setMediaItems(songs.map(Song::toMediaItem), index, positionMs)
            queued = songs
        } else {
            player.seekTo(index, positionMs)
        }
        player.prepare()
        player.play()
    }

    private fun updatePlayer() {
        val player = controller ?: return
        val item = player.currentMediaItem
        val id = item?.mediaId?.toLongOrNull() ?: -1L
        val title = item?.mediaMetadata?.title
        ui.visualizer.playing = player.isPlaying
        ui.miniPanel.isVisible = item != null
        ui.miniTitle.text = title
        ui.playerTitle.text = title ?: getString(R.string.nothing_playing)
        ui.playerArtist.text = if (item == null) getString(R.string.pick_a_song) else item.mediaMetadata.artist
        val active = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        for (button in listOf(ui.playPause, ui.miniPlay)) {
            button.setImageResource(if (active) R.drawable.ic_pause else R.drawable.ic_play)
            button.contentDescription = getString(if (active) R.string.pause else R.string.play)
        }
        adapter.setCurrent(id)
        ui.cut.isVisible = item != null
        val song = currentSong()
        if (song != null && song.id != miniCoverId) {
            miniCoverId = song.id
            covers.show(song, ui.miniCover)
        }
        if (id >= 0) ui.visualizer.setColors(Song.colors(id))
        updateProgress()
        ui.visualizer.wake()
    }

    private fun updateProgress() {
        val player = controller ?: return
        if (seeking) return
        val length = player.duration.coerceAtLeast(0)
        ui.seek.progress = if (length > 0) (player.currentPosition * ui.seek.max / length).toInt() else 0
        ui.timeNow.text = formatTime(player.currentPosition)
        ui.timeTotal.text = formatTime(length)
    }

    // ---- Ringtone ----

    private fun setUpTone() {
        ui.waveform.onRangeChanged = {
            stopPreview()
            showRange()
        }
        fun nudge(view: NudgeBinding, move: (Long) -> Unit) {
            view.minus.setOnClickListener { move(-NUDGE_MS) }
            view.plus.setOnClickListener { move(NUDGE_MS) }
            LiquidTouch.attach(view.minus)
            LiquidTouch.attach(view.plus)
        }
        nudge(ui.startNudge) { ui.waveform.moveStart(ui.waveform.startMs + it) }
        nudge(ui.endNudge) { ui.waveform.moveEnd(ui.waveform.endMs + it) }
        ui.types.children.forEachIndexed { i, view ->
            view.isSelected = i == toneType.ordinal
            view.setOnClickListener {
                toneType = ToneType.entries[i]
                ui.types.children.forEach { it.isSelected = it === view }
            }
        }
        ui.preview.setOnClickListener { if (previewing) stopPreview() else startPreview() }
        ui.save.setOnClickListener { saveTone() }
    }

    private fun openTone(song: Song) {
        if (song != toneSong) setToneSong(song)
        show(Tab.TONE)
    }

    private fun setToneSong(song: Song) {
        toneSong = song
        ui.toneEmpty.isVisible = false
        ui.tonePanel.isVisible = true
        ui.toneTitle.text = song.title
        ui.waveform.reset(song.durationMs)
        val peaks = ui.waveform.peaks
        readJob?.cancel()
        readJob = lifecycleScope.launch {
            try {
                withContext(Dispatchers.Default) {
                    RingtoneMaker.readPeaks(applicationContext, song, peaks) { isActive }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Calmit", "Could not read ${song.uri}", e)
                toast(R.string.tone_read_failed)
            }
            ui.waveform.invalidate()
        }
    }

    private fun showRange() {
        val wave = ui.waveform
        fun label(name: Int, ms: Long) = "${getString(name)}\n${formatTime(ms)}.${ms % 1000 / 100}"
        ui.startNudge.value.text = label(R.string.start, wave.startMs)
        ui.endNudge.value.text = label(R.string.end, wave.endMs)
        ui.toneLength.text = getString(R.string.seconds_long, (wave.endMs - wave.startMs) / 1000f)
    }

    private fun startPreview() {
        val song = toneSong ?: return
        if (controller == null) return
        startAt(song, ui.waveform.startMs)
        previewing = true
        ui.preview.setText(R.string.stop)
    }

    private fun stopPreview() {
        if (!previewing) return
        previewing = false
        controller?.pause()
        ui.waveform.playheadMs = -1
        ui.preview.setText(R.string.preview)
    }

    private fun saveTone() {
        val song = toneSong ?: return
        val start = ui.waveform.startMs
        val end = ui.waveform.endMs
        val fade = ui.fade.isChecked
        val type = toneType
        stopPreview()
        ui.save.isEnabled = false
        ui.save.setText(R.string.saving)
        lifecycleScope.launch {
            try {
                val uri = withContext(Dispatchers.Default) {
                    RingtoneMaker.save(applicationContext, song, start, end, fade, type)
                }
                askToUse(song, uri, type)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Calmit", "Could not save clip", e)
                toast(R.string.save_failed)
            } finally {
                ui.save.isEnabled = true
                ui.save.setText(R.string.save)
            }
        }
    }

    private fun askToUse(song: Song, uri: Uri, type: ToneType) {
        ui.sheetText.text = getString(R.string.saved_message, song.title)
        ui.sheetYes.setOnClickListener {
            ui.sheet.close()
            useTone(uri, type)
        }
        ui.sheet.open()
        ui.page.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        updateBack()
    }

    private fun useTone(uri: Uri, type: ToneType) {
        if (Settings.System.canWrite(this)) {
            setTone(uri, type)
            return
        }
        waitingToSet = uri to type
        toast(R.string.allow_settings)
        startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private fun setTone(uri: Uri, type: ToneType) {
        val done = runCatching { RingtoneManager.setActualDefaultRingtoneUri(this, type.ringtoneType, uri) }
        toast(if (done.isSuccess) R.string.tone_set else R.string.tone_set_failed)
    }

    private fun toast(text: Int) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private companion object {
        const val NUDGE_MS = 100L
        const val KEY_TAB = "tab"
        const val KEY_TONE = "tone"
    }
}

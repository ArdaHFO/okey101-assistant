package com.okey101.assistant.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.LruCache
import android.view.Choreographer
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.os.HandlerCompat
import com.okey101.assistant.MainActivity
import com.okey101.assistant.ai.AiAdvisor
import com.okey101.assistant.ai.AiMoveValidator
import com.okey101.assistant.ai.AiSettings
import com.okey101.assistant.ai.StrategyContext
import com.okey101.assistant.calibration.CalibrationActivity
import com.okey101.assistant.calibration.CalibrationSession
import com.okey101.assistant.engine.Analysis
import com.okey101.assistant.engine.GameState
import com.okey101.assistant.engine.LocalMove
import com.okey101.assistant.engine.LocalMoveSuggestion
import com.okey101.assistant.engine.MoveKind
import com.okey101.assistant.engine.OkeyContext
import com.okey101.assistant.engine.OkeyEngine
import com.okey101.assistant.engine.Phase
import com.okey101.assistant.engine.RawTile
import com.okey101.assistant.engine.Tile
import com.okey101.assistant.engine.TurnAction
import com.okey101.assistant.engine.TurnTracker
import com.okey101.assistant.model.Profile
import com.okey101.assistant.model.ProfileStore
import com.okey101.assistant.model.RegionRect
import com.okey101.assistant.overlay.OverlayController
import com.okey101.assistant.vision.AndroidTileNumbers
import com.okey101.assistant.vision.DetectionConfig
import com.okey101.assistant.vision.HandReader
import com.okey101.assistant.vision.HandStripFinder
import com.okey101.assistant.vision.MlKitOcrGateway
import com.okey101.assistant.vision.PixelImage
import com.okey101.assistant.vision.PixelRect
import com.okey101.assistant.vision.RgbaFrame
import com.okey101.assistant.vision.TileDetector
import com.okey101.assistant.vision.TurnCue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/** Captures screen frames and publishes the local move once the hand and turn settle. */
class AssistantService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val ACTION_STOP = "com.okey101.assistant.STOP"
        const val ACTION_CAPTURE_CALIBRATION = "com.okey101.assistant.CAPTURE_CALIBRATION"
        const val CHANNEL_ID = "okey_assistant"
        const val CAL_CHANNEL_ID = "okey_calibration"
        const val NOTIF_ID = 1001
        const val CAL_NOTIF_ID = 1002
        const val CAPTURE_COUNTDOWN_SECONDS = 5
        const val EXTRA_COUNTDOWN_SECONDS = "countdown_seconds"
        const val EXTRA_AUTO_SETUP = "auto_setup"
        const val FRAME_INTERVAL_MS = 26L
        private const val TURN_FRAME_INTERVAL_MS = 14L
        private const val ACTIVE_CAPTURE_WAKE_TIMEOUT_MS = 50L
        private const val CAPTURE_WAKE_TIMEOUT_MS = 120L
        private const val PAUSED_INTERVAL_MS = 225L
        const val MARKER_SETTLE_MS = 105L
        const val AI_COOLDOWN_MS = 30_000L
        const val AI_STRATEGY_COOLDOWN_MS = 8_000L
        const val NOTIF_MIN_INTERVAL_MS = 5000L

        private val runningState = MutableStateFlow(false)
        val running = runningState.asStateFlow()
        val isRunning: Boolean get() = runningState.value
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val moveHandler = HandlerCompat.createAsync(Looper.getMainLooper())
    private val captureThread = HandlerThread("Okey screen frames")
    private val captureHandler by lazy {
        captureThread.start()
        Handler(captureThread.looper)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val readerLock = Any()
    private val captureDigest by lazy { MessageDigest.getInstance("SHA-256") }
    private val analysisGeneration = AtomicInteger()
    private val inputGeneration = AtomicInteger()
    private val liveFrames = Channel<LiveFrame>(Channel.CONFLATED)
    private val captureSignals = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var latestFrame: FrameIdentity? = null
    private var captureCache: CaptureCache? = null
    private var lastCaptureWasMasked = false

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    @Volatile private var imageReader: ImageReader? = null
    @Volatile private var screenWidth = 0
    @Volatile private var screenHeight = 0
    @Volatile private var fullDisplayCoordinates = true
    private var frameJob: Job? = null

    private var ocr: MlKitOcrGateway? = null
    @Volatile private var profile: Profile? = null
    private var profileRev = -1
    private var loadedWidth = 0
    private var loadedHeight = 0
    private var profileSizeMismatch = false
    private var analysisProfile: Profile? = null
    private var handReader: HandReader? = null
    private var handReading: RegionReading<List<HandReader.LabeledTile>>? = null
    private var indicatorReading: RegionReading<RawTile>? = null
    private var discardReading: RegionReading<RawTile>? = null
    private var fallbackJob: Job? = null
    private var requestedFallback: FrameIdentity? = null
    @Volatile private var fallbackReading: FallbackReading? = null

    private var overlay: OverlayController? = null
    private var lastPanelModel: OverlayController.PanelModel? = null
    @Volatile private var autoWatch = true
    @Volatile private var opened = false
    private val manualOpened = AtomicReference<Boolean?>()
    private val forcedAnalysis = AtomicBoolean()
    private var noProfileShown = false

    private val turnTracker = TurnTracker()
    private var lastSeenCount = 0
    private var emptySinceMs: Long? = null
    private var lastFrameKey: FrameKey? = null
    private var retryReading = false
    @Volatile private var lastAction: String? = null
    private var cachedIndicator: RawTile.Concrete? = null
    private var pendingIndicator: RawTile.Concrete? = null
    private var lastDiscard: RawTile? = null
    private var visibleDiscard: RawTile? = null
    private var offeredDiscard: RawTile? = null
    private var requiredPlacement: RawTile? = null
    private var expectedPlacement: ExpectedPlacement? = null
    private val localAnalyses = LruCache<GameState, Analysis>(8)
    private class ObsoleteFrame : RuntimeException(null, null, false, false)
    private data class ExpectedPlacement(val indicator: RawTile.Concrete, val remaining: Map<Tile, Int>)
    private val discardHistory = ArrayList<RawTile>()

    private var lastNotifText = ""
    private var lastNotifAt = 0L
    private var lastErrorNotifAt = 0L

    private data class HandImage(val crop: PixelImage, val readings: List<RawTile?>)
    @Volatile private var lastHandImage: HandImage? = null
    private data class AiAdviceKey(
        val hand: List<Tile>, val phase: Phase, val move: String,
        val discard: RawTile?, val settings: AiSettings,
    )
    private var aiAdviceJob: Job? = null
    @Volatile private var lastAiAdvice: AiAdviceKey? = null
    private var lastAiCallAt = 0L
    private var lastAiStrategyAt = 0L

    @Volatile private var autoSetupInProgress = false
    @Volatile private var forceCalibrationFrame = false
    private var captureCountdownActive = false
    @Volatile private var autoSetupRequested = true

    private val notificationManager: NotificationManager
        get() = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    // ------------------------------------------------------------ lifecycle

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        createCalibrationChannel()
        CalibrationSession.removeLegacyCapture(this)
        ocr = MlKitOcrGateway()
        scope.launch { AndroidTileNumbers.warm() }
        overlay = OverlayController(this, object : OverlayController.Listener {
            override fun onAnalyzeNow() {
                forcedAnalysis.set(true)
                captureSignals.trySend(Unit)
            }

            override fun onAutoToggled(enabled: Boolean) {
                autoWatch = enabled
                invalidateInput()
                forcedAnalysis.set(enabled)
                captureSignals.trySend(Unit)
                overlay?.setPanelButtonLabels(autoWatch, opened)
                if (!enabled) showReading("Takip duraklatıldı", "Takibi açabilir veya tek kare tarayabilirsin.")
                updateNotification(if (enabled) "Ekran takibi açık" else "Ekran takibi duraklatıldı")
            }

            override fun onOpenedToggled(isOpened: Boolean) {
                manualOpened.set(isOpened)
                opened = isOpened
                invalidateInput()
                forcedAnalysis.set(true)
                captureSignals.trySend(Unit)
                showReading("El durumu güncellendi", "Yeni kareyi okuyorum.")
                overlay?.setPanelButtonLabels(autoWatch, opened)
            }

            override fun onAiCheck() {
                runAiSecondOpinion()
            }

            override fun onCalibrate(automatic: Boolean) {
                if (CalibrationSession.ready.value) {
                    startActivity(Intent(this@AssistantService, CalibrationActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    return
                }
                val delay = if (automatic) CAPTURE_COUNTDOWN_SECONDS else 0
                beginCaptureCountdown(delay, autoSetup = automatic)
            }

            override fun onStopService() {
                stopSelf()
            }
        })
        scope.launch(Dispatchers.Main.immediate) {
            CalibrationSession.ready.collect { overlay?.setCalibrationReady(it) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_CAPTURE_CALIBRATION) {
            val secs = intent.getIntExtra(EXTRA_COUNTDOWN_SECONDS, CAPTURE_COUNTDOWN_SECONDS)
            val auto = intent.getBooleanExtra(EXTRA_AUTO_SETUP, true)
            beginCaptureCountdown(secs, autoSetup = auto)
            return START_NOT_STICKY
        }

        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_RESULT_DATA)

        if (code == 0 || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundCompat()
        if (projection == null) {
            try {
                startProjection(code, data)
            } catch (e: Exception) {
                updateNotification("Ekran izleme başlatılamadı: ${e.message ?: "bilinmeyen hata"}")
                mainHandler.postDelayed({ stopSelf() }, 1200)
                return START_NOT_STICKY
            }
        }
        loadProfileIfNeeded(force = true)

        val overlayOk = overlay?.show() ?: false
        if (!overlayOk) {
            updateNotification("Üstte gösterme izni gerekli — servis durduruldu")
            mainHandler.postDelayed({ stopSelf() }, 1200)
            return START_NOT_STICKY
        }
        overlay?.setPanelButtonLabels(autoWatch, opened)
        runningState.value = true
        startFrameLoop()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runningState.value = false
        captureCountdownActive = false
        CalibrationSession.clear()
        CalibrationSession.removeLegacyCapture(this)
        mainHandler.removeCallbacksAndMessages(null)
        moveHandler.removeCallbacksAndMessages(null)
        runCatching { notificationManager.cancel(CAL_NOTIF_ID) }
        liveFrames.close()
        captureSignals.close()
        scope.cancel()
        shutdownProjection()
        if (captureThread.isAlive) captureThread.quitSafely()
        ocr?.close()
        overlay?.close()
        super.onDestroy()
    }

    // ------------------------------------------------------------ projection

    private fun startProjection(code: Int, data: Intent) {
        val manager = getSystemService(MediaProjectionManager::class.java)
        val session = checkNotNull(manager.getMediaProjection(code, data)) { "Ekran paylaşımı başlatılamadı" }
        session.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post { stopSelf() }
            }

            override fun onCapturedContentResize(width: Int, height: Int) {
                resizeProjection(width, height)
            }
        }, mainHandler)
        projection = session
        val (width, height) = screenSize()
        val reader = newImageReader(width, height)
        synchronized(readerLock) {
            screenWidth = width
            screenHeight = height
            imageReader = reader
            fullDisplayCoordinates = true
            virtualDisplay = session.createVirtualDisplay(
                "okey_capture", width, height, resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, mainHandler,
            )
        }
        checkNotNull(virtualDisplay) { "Ekran yakalama başlatılamadı" }
    }

    private fun newImageReader(width: Int, height: Int): ImageReader =
        ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ source ->
                if (source === imageReader) captureSignals.trySend(Unit)
            }, captureHandler)
        }

    private fun screenSize(): Pair<Int, Int> {
        val windowManager = getSystemService(android.view.WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun resizeProjection(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val displaySize = screenSize()
        synchronized(readerLock) {
            val display = virtualDisplay ?: return
            fullDisplayCoordinates = displaySize.first == width && displaySize.second == height
            if (screenWidth == width && screenHeight == height) return
            val previous = imageReader
            val reader = newImageReader(width, height)
            try {
                display.resize(width, height, resources.displayMetrics.densityDpi)
                display.surface = reader.surface
            } catch (e: Exception) {
                reader.close()
                reportError("Ekran boyutu", e)
                return
            }
            imageReader = reader
            screenWidth = width
            screenHeight = height
            previous?.close()
        }
        invalidateInput()
        overlay?.setMarkers(emptyList())
        forcedAnalysis.set(true)
        captureSignals.trySend(Unit)
    }

    private fun shutdownProjection() {
        synchronized(readerLock) {
            runCatching { virtualDisplay?.release() }
            virtualDisplay = null
            runCatching { imageReader?.close() }
            imageReader = null
        }
        runCatching { projection?.stop() }
        projection = null
    }

    private fun startFrameLoop() {
        if (frameJob?.isActive == true) return
        scope.launch {
            for (frame in liveFrames) {
                try {
                    analyzeLatest(frame)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reportError("Taş okuma", e)
                    showReading("Kare okunamadı", "Bir sonraki kareyi bekliyorum.", frame.identity)
                }
            }
        }
        captureSignals.trySend(Unit)
        frameJob = scope.launch(captureHandler.asCoroutineDispatcher("Okey capture")) {
            var nextAllowedAt = 0L
            while (isActive) {
                val wakeTimeout = if (autoWatch) ACTIVE_CAPTURE_WAKE_TIMEOUT_MS else CAPTURE_WAKE_TIMEOUT_MS
                withTimeoutOrNull(wakeTimeout) { captureSignals.receiveCatching() }
                if (!forcedAnalysis.get() && !forceCalibrationFrame) {
                    delay((nextAllowedAt - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                }
                val began = SystemClock.elapsedRealtime()
                try {
                    processFrame()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reportError("Kare işleme", e)
                    showReading("Kare okunamadı", "Bir sonraki kareyi bekliyorum.")
                }
                val interval = when {
                    !autoWatch -> PAUSED_INTERVAL_MS
                    latestFrame?.let { it.sightings == 1 || it.key.turnSignal == true } == true -> TURN_FRAME_INTERVAL_MS
                    else -> FRAME_INTERVAL_MS
                }
                val visibleGap = if (lastCaptureWasMasked) 18L else 0L
                nextAllowedAt = maxOf(began + interval, SystemClock.elapsedRealtime() + visibleGap)
            }
        }
    }

    private fun reportError(where: String, e: Exception) {
        val now = System.currentTimeMillis()
        if (now - lastErrorNotifAt < 30_000L) return
        lastErrorNotifAt = now
        updateNotification("$where: ${e.message?.take(100) ?: e.javaClass.simpleName}")
    }

    private data class FrameKey(
        val hand: Long,
        val indicator: Long?,
        val discard: Long?,
        val turnSignal: Boolean?,
    )

    private data class CapturedRegion(
        val region: PixelRect,
        val image: PixelImage,
        val fingerprint: ByteArray?,
        val key: Long,
    )

    private data class CaptureAreas(
        val hand: CapturedRegion,
        val indicator: CapturedRegion?,
        val discard: CapturedRegion?,
        val cue: PixelImage?,
    )

    private data class CaptureCache(val generation: Int, val areas: CaptureAreas)

    private data class FrameIdentity(
        val profile: Profile,
        val reader: ImageReader,
        val generation: Int,
        val key: FrameKey,
        val sightings: Int,
    )

    private data class LiveFrame(
        val identity: FrameIdentity,
        val areas: CaptureAreas,
        val forced: Boolean,
        val clearTurnCue: Boolean,
        val unobstructed: Boolean,
    )

    private data class FallbackReading(
        val identity: FrameIdentity,
        val hand: List<HandReader.LabeledTile>?,
        val indicator: RawTile?,
        val discard: RawTile?,
    )

    private data class RegionReading<T>(val key: Long, val region: CapturedRegion, val value: T) {
        fun reuse(key: Long, current: CapturedRegion): T? {
            if (key != this.key || current.image.width != region.image.width || current.image.height != region.image.height) return null
            val before = region.fingerprint
            val after = current.fingerprint
            val samePixels = if (before != null && after != null) before.contentEquals(after)
                else region.image.pixels.contentEquals(current.image.pixels)
            return value.takeIf { samePixels }
        }
    }

    private fun isSameInput(frame: FrameIdentity): Boolean =
        isRunning && !CalibrationActivity.isOpen && frame.generation == inputGeneration.get() &&
            frame.profile === profile && frame.reader === imageReader

    private fun isCurrent(frame: FrameIdentity): Boolean =
        isSameInput(frame) &&
            latestFrame?.let { it.generation == frame.generation && it.key == frame.key } == true

    private fun observedTwice(frame: FrameIdentity): Boolean =
        frame.sightings >= 2 ||
            latestFrame?.let { it.generation == frame.generation && it.key == frame.key && it.sightings >= 2 } == true

    private suspend fun processFrame() {
        lastCaptureWasMasked = false
        if (CalibrationActivity.isOpen) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val (width, height) = screenSize()
            if (width != screenWidth || height != screenHeight) {
                withContext(Dispatchers.Main.immediate) { resizeProjection(width, height) }
            }
        }
        loadProfileIfNeeded(force = false)
        val reader = imageReader ?: return
        if (forceCalibrationFrame) {
            val full = captureCleanFrame(reader, emptyList(), fullScreen = true) { it.decodeRegion() } ?: return
            if (reader !== imageReader) return
            invalidateInput()
            calibrateFrom(full)
            forceCalibrationFrame = false
            return
        }
        val prof = profile
        val hand = prof?.handRegion
        if (prof == null || hand == null) {
            updatePanelNoProfileOnce()
            return
        }
        if (!autoWatch && !forcedAnalysis.get()) return

        val generation = inputGeneration.get()
        val regions = if (!fullDisplayCoordinates) emptyList() else {
            listOfNotNull(hand, prof.indicatorRegion, prof.discardRegion, prof.turnRegion).map { it.screenRect() }
        }
        val cached = captureCache?.takeIf { it.generation == generation }?.areas
        val areas = captureCleanFrame(reader, regions, fullScreen = !fullDisplayCoordinates) { image ->
            CaptureAreas(
                image.decodeLiveRegion(hand.pixelRect(), cached?.hand),
                prof.indicatorRegion?.let { image.decodeLiveRegion(it.pixelRect(), cached?.indicator) },
                prof.discardRegion?.let { image.decodeLiveRegion(it.pixelRect(), cached?.discard) },
                prof.turnRegion?.let { image.decodeRegion(it.pixelRect()) },
            )
        } ?: return
        if (reader !== imageReader || prof !== profile || generation != inputGeneration.get()) return
        captureCache = CaptureCache(generation, areas)

        val cue = areas.cue?.let { TurnCue.assess(prof.turnReference, it) }
        val key = FrameKey(areas.hand.key, areas.indicator?.key, areas.discard?.key, cue?.active)
        val previous = latestFrame
        val sightings = if (previous?.generation == generation && previous.key == key &&
            previous.profile === prof && previous.reader === reader
        ) minOf(previous.sightings + 1, 2) else 1
        val identity = FrameIdentity(prof, reader, generation, key, sightings)
        latestFrame = identity
        liveFrames.trySend(LiveFrame(
            identity, areas, forcedAnalysis.getAndSet(false), cue == TurnCue.Match.CLEAR,
            unobstructed = !lastCaptureWasMasked && fullDisplayCoordinates,
        ))
    }

    /**
     * Mask just our own overlapping windows and wait for a newer compositor frame.
     * Copy the calibrated regions while the Image is open; OCR runs on a separate coroutine.
     */
    private suspend fun <T> captureCleanFrame(
        reader: ImageReader,
        regions: List<Rect>,
        fullScreen: Boolean,
        decode: (Image) -> T,
    ): T? {
        val controller = overlay ?: return readLatestFrame(reader, decode = decode)
        if (!fullScreen) {
            val token = controller.cleanCaptureToken(regions)
            if (token != null) {
                val frame = readLatestFrame(reader, decode = decode)
                if (controller.cleanCaptureToken(regions) === token) return frame
            }
        }
        var restoreOverlay = false
        return try {
            withContext(Dispatchers.Main.immediate) {
                restoreOverlay = true
                restoreOverlay = controller.beginCapture(regions, fullScreen)
            }
            if (!restoreOverlay) return readLatestFrame(reader, decode = decode)
            lastCaptureWasMasked = true
            val previous = synchronized(readerLock) {
                if (reader === imageReader) reader.acquireLatestImage()?.use { it.timestamp } ?: Long.MIN_VALUE
                else Long.MAX_VALUE
            }
            if (waitForOverlayMask(fullScreen)) return readAfterMask(reader, previous, decode)
            readLatestFrame(reader, previous, decode) ?: run {
                delay(35L)
                readLatestFrame(reader, previous, decode)
            }
        } finally {
            if (restoreOverlay) withContext(NonCancellable + Dispatchers.Main.immediate) { controller.endCapture() }
        }
    }

    private suspend fun waitForOverlayMask(fullScreen: Boolean): Boolean {
        if (fullScreen) {
            delay(MARKER_SETTLE_MS)
            return false
        }
        val began = SystemClock.elapsedRealtime()
        val framesArrived = withTimeoutOrNull(72L) {
            withContext(Dispatchers.Main.immediate) {
                repeat(2) {
                    suspendCancellableCoroutine<Unit> { continuation ->
                        val scheduler = Choreographer.getInstance()
                        val callback = Choreographer.FrameCallback { continuation.resume(Unit) }
                        scheduler.postFrameCallback(callback)
                        continuation.invokeOnCancellation { mainHandler.post { scheduler.removeFrameCallback(callback) } }
                    }
                }
            }
            true
        } == true
        val settleMs = if (framesArrived) 55L else MARKER_SETTLE_MS
        delay((settleMs - (SystemClock.elapsedRealtime() - began)).coerceAtLeast(0))
        return framesArrived
    }

    /**
     * A projected frame can be queued before the overlay's hide reaches the display.
     * Prefer the image after the buffered one, and keep the buffered frame for static screens.
     */
    private suspend fun <T> readAfterMask(reader: ImageReader, previous: Long, decode: (Image) -> T): T? {
        val queued = synchronized(readerLock) {
            if (reader !== imageReader) return@synchronized null
            reader.acquireLatestImage()?.let { it to it.timestamp }
        }
        try {
            val newerThan = maxOf(previous, queued?.second ?: previous)
            val deadline = SystemClock.elapsedRealtime() + 48L
            while (true) {
                readLatestFrame(reader, newerThan, decode)?.let { return it }
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0 ||
                    withTimeoutOrNull(remaining) { captureSignals.receiveCatching().getOrNull() } == null
                ) break
            }
            return synchronized(readerLock) {
                if (reader !== imageReader || queued == null || queued.second <= previous) null
                else decode(queued.first)
            }
        } finally {
            queued?.first?.close()
        }
    }

    private fun <T> readLatestFrame(
        reader: ImageReader,
        newerThan: Long = Long.MIN_VALUE,
        decode: (Image) -> T,
    ): T? = synchronized(readerLock) {
        if (reader !== imageReader) return@synchronized null
        reader.acquireLatestImage()?.use { image ->
            if (image.timestamp <= newerThan) return@use null
            decode(image)
        }
    }

    private fun Image.decodeRegion(region: PixelRect = PixelRect(0, 0, width, height)): PixelImage {
        val plane = planes[0]
        return RgbaFrame.decode(width, height, plane.buffer, plane.rowStride, plane.pixelStride, region)
    }

    private fun Image.decodeLiveRegion(region: PixelRect, cached: CapturedRegion?): CapturedRegion {
        val plane = planes[0]
        val buffer = plane.buffer
        val fingerprint = RgbaFrame.packedFingerprint(
            width, height, buffer, plane.rowStride, plane.pixelStride, region, captureDigest,
        )
        if (fingerprint != null && cached != null && cached.region == region &&
            cached.fingerprint?.contentEquals(fingerprint) == true
        ) return cached
        val image = RgbaFrame.decode(width, height, buffer, plane.rowStride, plane.pixelStride, region)
        return CapturedRegion(region, image, fingerprint, quickHash(image))
    }

    private fun RegionRect.pixelRect() = PixelRect(x, y, w, h)
    private fun RegionRect.screenRect() = Rect(x, y, x + w, y + h)

    private fun quickHash(image: PixelImage): Long {
        var hash = 31L * image.width + image.height
        for (y in 0 until image.height step 3) {
            val row = y * image.width
            for (x in 0 until image.width step 3) hash = hash * 31 + image.pixels[row + x]
        }
        return hash
    }

    private fun calibrateFrom(frame: PixelImage) {
        val automatic = autoSetupRequested
        autoSetupInProgress = true
        scope.launch {
            try {
                val draft = if (automatic) suggestCalibration(frame) else CalibrationSession.Draft(frame)
                withContext(Dispatchers.Main.immediate) {
                    if (isRunning) {
                        CalibrationSession.prepare(draft)
                        notifyCalibrationReady()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportError("Oyun kurulumu", e)
                withContext(Dispatchers.Main.immediate) {
                    if (isRunning) {
                        CalibrationSession.prepare(CalibrationSession.Draft(frame))
                        notifyCalibrationReady()
                    }
                }
            } finally {
                autoSetupInProgress = false
            }
        }
    }

    private suspend fun analyzeLatest(frame: LiveFrame) {
        val identity = frame.identity
        if (!isCurrent(identity)) return
        val prof = identity.profile
        if (analysisProfile !== prof) {
            resetTable()
            localAnalyses.evictAll()
            handReading = null
            indicatorReading = null
            discardReading = null
            handReader = makeReader(prof)
            requestedFallback = null
            fallbackReading = null
            analysisProfile = prof
        }
        manualOpened.getAndSet(null)?.let {
            opened = it
            expectedPlacement = null
        }
        if (!frame.forced && !turnTracker.needsConfirmation && pendingIndicator == null &&
            identity.key == lastFrameKey && !retryReading
        ) return
        analyzeFrame(frame, checkNotNull(handReader))
        if (isCurrent(identity)) lastFrameKey = identity.key
    }

    private fun makeReader(prof: Profile): HandReader = HandReader(
        ocr = checkNotNull(ocr),
        templates = ProfileStore.loadTemplates(this, prof),
        detector = TileDetector(DetectionConfig(expectedTileWidth = prof.expectedTileWidth)),
        localNumber = AndroidTileNumbers::read,
    )

    private fun sameImage(a: FrameIdentity, b: FrameIdentity): Boolean =
        a.generation == b.generation && a.profile === b.profile && a.reader === b.reader && a.key == b.key

    private fun requestFallback(frame: LiveFrame, needsHand: Boolean, needsIndicator: Boolean, needsDiscard: Boolean) {
        val identity = frame.identity
        if (!isCurrent(identity) || (!frame.forced && !observedTwice(identity)) || fallbackJob?.isActive == true) return
        if (requestedFallback?.let { sameImage(it, identity) } == true && !frame.forced) return
        requestedFallback = identity
        fallbackJob = scope.launch {
            try {
                val reader = makeReader(identity.profile)
                val hand = if (needsHand) reader.readHand(frame.areas.hand.image) else null
                if (!isCurrent(identity)) return@launch
                val indicator = if (needsIndicator) frame.areas.indicator?.let { reader.readSingleTile(it.image).toRawTile() }
                    else null
                if (!isCurrent(identity)) return@launch
                val discard = if (needsDiscard) frame.areas.discard?.let { reader.readSingleTile(it.image).toRawTile() }
                    else null
                if (!isCurrent(identity)) return@launch
                fallbackReading = FallbackReading(identity, hand, indicator, discard)
                liveFrames.trySend(frame.copy(forced = false))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportError("OCR", e)
            }
        }
    }

    private suspend fun analyzeFrame(frame: LiveFrame, reader: HandReader) {
        val identity = frame.identity
        val prof = identity.profile
        val key = identity.key
        val signal = key.turnSignal
        val (handArea, indicatorCrop, discardCrop) = frame.areas
        val handCrop = handArea.image
        var generation = analysisGeneration.get()
        val repaired = fallbackReading?.takeIf { sameImage(it.identity, identity) }
        val labeled = handReading?.reuse(key.hand, handArea) ?: repaired?.hand
            ?: reader.readHand(handCrop, allowGeneralOcr = false)
        val readings = labeled.map { it.reading.toRawTile() }
        val hand = readings.filterNotNull()
        val canTrackOlderPlay = frame.clearTurnCue && labeled.size == 22 && hand.size == 22
        fun canUseFrame() = isSameInput(identity) && analysisGeneration.get() == generation &&
            (canTrackOlderPlay || isCurrent(identity))
        if (labeled.isNotEmpty() && hand.size == labeled.size) {
            handReading = RegionReading(key.hand, handArea, labeled)
        }
        if (!canUseFrame()) return
        if (isCurrent(identity)) lastHandImage = HandImage(handCrop, readings)

        if (labeled.isEmpty() || hand.size != labeled.size || hand.size > 22 ||
            hand.groupingBy { it }.eachCount().values.any { it > 2 }
        ) {
            if (!isCurrent(identity)) return
            turnTracker.unreadable()
            if (labeled.size in 1..22 && hand.size < labeled.size && repaired == null) {
                requestFallback(frame, needsHand = true, needsIndicator = indicatorCrop != null, needsDiscard = discardCrop != null)
            }
            val now = SystemClock.elapsedRealtime()
            emptySinceMs = if (labeled.isEmpty()) emptySinceMs ?: now else null
            if (lastSeenCount != 0 && emptySinceMs?.let { now - it >= 1_300L } == true) resetTable()
            retryReading = true
            showReading("Eli doğruluyorum", if (labeled.isEmpty()) "Oyun elini ekranda görünür tut." else
                "${hand.size}/${labeled.size} taş okunabildi. Netleşince hamle görünecek.", identity)
            return
        }
        emptySinceMs = null

        val newDeal = lastSeenCount in 1..19 && hand.size >= 21
        val indicator = if (indicatorCrop != null && key.indicator != null) {
            val value = (indicatorReading?.reuse(key.indicator, indicatorCrop)
                ?: repaired?.indicator ?: reader.readSingleTile(indicatorCrop.image, allowGeneralOcr = false).toRawTile()) as? RawTile.Concrete
            if (value != null) indicatorReading = RegionReading(key.indicator, indicatorCrop, value)
            value
        } else null
        if (!canUseFrame()) return
        if (indicator != null && indicator != cachedIndicator && cachedIndicator != null) {
            if (indicator == pendingIndicator) {
                resetTable()
                generation = analysisGeneration.get()
                cachedIndicator = indicator
            } else {
                pendingIndicator = indicator
                showReading("Göstergeyi doğruluyorum", "Yeni el kontrol ediliyor.", identity)
                return
            }
        } else {
            if (indicator != null) cachedIndicator = indicator
            pendingIndicator = null
        }
        val acceptedIndicator = cachedIndicator
        val normalized = OkeyContext.fromRawIndicator(acceptedIndicator)?.normalizeAll(hand)
        if (normalized != null && normalized.groupingBy { it }.eachCount().values.any { it > 2 }) {
            if (!isCurrent(identity)) return
            turnTracker.unreadable()
            retryReading = true
            showReading("El ve gösterge uyuşmadı", "Yeni bir kareyi bekliyorum.", identity)
            return
        }

        val discardTop = if (discardCrop != null && key.discard != null) {
            val value = discardReading?.reuse(key.discard, discardCrop) ?: repaired?.discard
                ?: reader.readSingleTile(discardCrop.image, allowGeneralOcr = false).toRawTile()
            if (value != null) discardReading = RegionReading(key.discard, discardCrop, value)
            value
        } else null
        if (!canUseFrame()) return

        val engine = OkeyEngine(prof.ruleConfig())
        // A still-active turn and the exact tiles left by the verified placement corroborate it.
        val followsPlan = signal == true && hand.size < lastSeenCount && expectedPlacement?.let { plan ->
            plan.indicator == acceptedIndicator && normalized?.groupingBy { it }?.eachCount() == plan.remaining
        } == true
        var tracked = turnTracker.observe(
            hand, signal, opened, independentlyConfirmed = observedTwice(identity) || followsPlan,
            clearTurnCue = frame.clearTurnCue,
            verifiedFreshRack = frame.unobstructed && indicator != null && indicator == acceptedIndicator &&
                (!opened || newDeal),
            newDiscard = discardTop?.takeIf { it != (visibleDiscard ?: lastDiscard) },
        ) { removed ->
            followsPlan || engine.isLegalPlacement(removed, acceptedIndicator, opened)
        }
        if (!tracked.settled) {
            showReading("Sıra doğrulanıyor", "${hand.size} taş · Elin durulmasını bekliyorum.", identity)
            return
        }
        if (newDeal && lastSeenCount != 0) {
            resetTable()
            generation = analysisGeneration.get()
            cachedIndicator = acceptedIndicator
            repeat(2) { tracked = turnTracker.observe(hand, signal, opened) { false } }
        }
        lastSeenCount = hand.size
        val needsIndicator = indicator == null && indicatorCrop != null
        val needsDiscard = tracked.phase == Phase.DRAW && discardTop == null && discardCrop != null
        retryReading = repaired == null && (needsIndicator || needsDiscard)
        if (retryReading) requestFallback(frame, needsHand = false, needsIndicator = needsIndicator, needsDiscard = needsDiscard)
        when (val action = tracked.action) {
            is TurnAction.Drew -> lastAction = "Çektin · ${action.tile}"
            is TurnAction.Discarded -> lastAction = "Attın · ${action.tile}"
            is TurnAction.Placed -> {
                if (action.opened) opened = true
                lastAction = if (action.opened) "101 açtın · ${action.count} taş" else "Masaya koydun · ${action.count} taş"
            }
            null -> Unit
        }

        val drawn = (tracked.action as? TurnAction.Drew)?.tile
        if (drawn != null) {
            expectedPlacement = null
            requiredPlacement = drawn.takeIf {
                it == visibleDiscard && discardTop != it && (discardTop != null || offeredDiscard == it)
            }
        } else if (tracked.phase != Phase.PLAY || tracked.action is TurnAction.Placed) {
            requiredPlacement = null
        }
        visibleDiscard = discardTop
        if (discardTop != null && discardTop != lastDiscard) {
            lastDiscard = discardTop
            if (discardHistory.size == 8) discardHistory.removeAt(0)
            discardHistory.add(discardTop)
        }
        // A valid older observation can establish the turn phase for the next rack.
        // The current image is still required to present or request advice.
        if (!isCurrent(identity)) {
            if (tracked.phase != Phase.PLAY) offeredDiscard = null
            return
        }
        val active = tracked.phase == Phase.PLAY || tracked.phase == Phase.DRAW
        val game = if (active && (acceptedIndicator != null || tracked.phase == Phase.DRAW)) {
            GameState(hand, acceptedIndicator, opened,
                discardTop = discardTop.takeIf { acceptedIndicator != null }, phaseHint = tracked.phase,
                requiredPlacement = requiredPlacement)
        } else null
        val analysis = game?.let { current ->
            localAnalyses[current] ?: try {
                engine.analyzeLive(current) {
                    if (!isCurrent(identity)) throw ObsoleteFrame()
                }.also { localAnalyses.put(current, it) }
            } catch (_: ObsoleteFrame) {
                return
            }
        }
        val move = analysis?.let { LocalMove.build(it, discardTop) }
        if (!isSameInput(identity) || analysisGeneration.get() != generation) return
        expectedPlacement = expectedPlacement(acceptedIndicator, analysis, move)
        if (!isCurrent(identity)) return
        if (tracked.phase != Phase.PLAY) {
            offeredDiscard = discardTop.takeIf { move?.kind == MoveKind.TAKE_DISCARD }
        }
        val status = when (tracked.phase) {
            Phase.PLAY -> if (move == null) "Sıra sende · Hamle doğrulanamadı" else "Sıra sende"
            Phase.DRAW -> "Sıra sende"
            Phase.WAITING_TURN -> if (signal == false) "Rakibin sırası" else "Taş çekmeyi bekliyorum"
            Phase.IRREGULAR -> "Sıra belirsiz"
        }
        val handDetails = buildList {
            add("${hand.size} taş")
            val okey = OkeyContext.fromRawIndicator(acceptedIndicator)?.okeyTile
            if (okey != null) add("Okey $okey")
            if (discardTop != null) add("Yerde $discardTop")
        }.joinToString(" · ")
        val info = buildList {
            if (prof.turnReference.isEmpty()) add("Çekişten önce sıranı algılamak için Elle kurulumda Sıra işaretini seç.")
            if (acceptedIndicator == null) add("Gösterge okunamadı. Gösterge bölgesini kontrol et.")
            if (!opened && analysis?.phase == Phase.PLAY && analysis.bestOpeningPoints < engine.config.minOpeningPoints) {
                add("Açılış puanı ${analysis.bestOpeningPoints}/${prof.ruleConfig().minOpeningPoints}")
            }
            if (opened) add("El açık")
        }
        val detail = when {
            move?.kind == MoveKind.DRAW_PILE && (discardTop == null || acceptedIndicator == null) ->
                "Yerdeki taş değerlendirilemedi."
            else -> move?.detail
        }
        val model = OverlayController.PanelModel(
            statusLine = status,
            handLine = if (active && move == null) {
                analysis?.warning ?: "Gösterge ve el bölgelerini kontrol et."
            } else handDetails,
            suggestions = info,
            bigMove = move?.text,
            bigMoveColor = move?.colorArgb ?: LocalMove.COLOR_DRAW,
            moveDetail = detail,
            lastAction = lastAction,
        )
        val markers = if (move != null && fullDisplayCoordinates) {
            markersFor(prof, labeled, analysis, move)
        } else emptyList()
        val frameGeneration = generation + 1
        if (!isCurrent(identity) || !analysisGeneration.compareAndSet(generation, frameGeneration)) return
        publish(model, markers, if (move != null) "SENDE" else "101", frameGeneration, identity)
        updateNotification(if (move == null) status else "$status · ${move.text}")
        if (move != null) requestAiAdvice(engine, game, analysis, move, discardTop, frameGeneration)
    }

    private fun expectedPlacement(
        indicator: RawTile.Concrete?,
        analysis: Analysis?,
        move: LocalMoveSuggestion?,
    ): ExpectedPlacement? {
        if (indicator == null || analysis == null || move == null || move.sets.isEmpty()) return null
        val remaining = analysis.handTiles.toMutableList()
        for (set in move.sets) {
            for (tile in set.tiles) if (!remaining.remove(tile.underlying)) return null
        }
        return ExpectedPlacement(indicator, remaining.groupingBy { it }.eachCount())
    }

    private fun markersFor(
        profile: Profile,
        labeled: List<HandReader.LabeledTile>,
        analysis: Analysis,
        move: LocalMoveSuggestion,
    ): List<OverlayController.MarkerSpec> {
        val region = profile.handRegion ?: return emptyList()
        fun marker(index: Int, label: String, color: Int): OverlayController.MarkerSpec {
            val box = labeled[index].rect
            return OverlayController.MarkerSpec(
                Rect(region.x + box.x, region.y + box.y, region.x + box.x + box.width, region.y + box.y + box.height),
                label, color,
            )
        }

        return when (move.kind) {
            MoveKind.DISCARD -> {
                val index = analysis.handTiles.indexOf(analysis.discard)
                if (index >= 0) listOf(marker(index, "AT", 0xFFFF8B79.toInt())) else emptyList()
            }
            MoveKind.OPEN, MoveKind.PLACE -> buildList {
                val used = BooleanArray(labeled.size)
                for ((number, set) in move.sets.withIndex()) {
                    for (tile in set.tiles) {
                        val index = analysis.handTiles.indices.firstOrNull { !used[it] && analysis.handTiles[it] == tile.underlying }
                            ?: continue
                        used[index] = true
                        add(marker(index, (number + 1).toString(), 0xFFA8EDC1.toInt()))
                    }
                }
            }
            MoveKind.TAKE_DISCARD -> profile.discardRegion?.let {
                listOf(OverlayController.MarkerSpec(it.screenRect(), "AL", 0xFFFFDD82.toInt()))
            }.orEmpty()
            MoveKind.DRAW_PILE -> emptyList()
        }
    }

    private fun showReading(status: String, summary: String, frame: FrameIdentity? = null) {
        if (frame != null && !isCurrent(frame)) return
        val generation = analysisGeneration.incrementAndGet()
        publish(OverlayController.PanelModel(status, summary, lastAction = lastAction), emptyList(), "101", generation, frame)
    }

    private fun publish(
        model: OverlayController.PanelModel,
        markers: List<OverlayController.MarkerSpec>,
        pill: String,
        generation: Int,
        frame: FrameIdentity? = null,
    ) {
        moveHandler.post {
            if (!isRunning || generation != analysisGeneration.get() || (frame != null && !isCurrent(frame))) return@post
            lastPanelModel = model
            overlay?.updatePanel(model)
            overlay?.setPillText(pill)
            overlay?.setPanelButtonLabels(autoWatch, opened)
            overlay?.setMarkers(markers)
        }
    }

    private fun requestAiAdvice(
        engine: OkeyEngine,
        game: GameState,
        analysis: Analysis,
        move: LocalMoveSuggestion,
        discardTop: RawTile?,
        generation: Int,
    ) {
        if (move.kind == MoveKind.PLACE || aiAdviceJob?.isActive == true) return
        val settings = AiSettings.load(this)
        if (settings.apiKey.isBlank()) return
        val now = SystemClock.elapsedRealtime()
        val key = AiAdviceKey(analysis.handTiles, analysis.phase, move.text, discardTop, settings)
        if (now - lastAiStrategyAt < AI_STRATEGY_COOLDOWN_MS || key == lastAiAdvice) return
        lastAiStrategyAt = now
        lastAiAdvice = key
        val history = discardHistory.map { it.toString() }
        aiAdviceJob = scope.launch {
            try {
                val details = engine.analyze(game)
                if (generation != analysisGeneration.get()) return@launch
                val ctx = StrategyContext(
                    handTiles = details.handTiles.map { it.toString() },
                    okeyTile = details.okeyTile?.toString(),
                    opened = details.opened,
                    discardTop = discardTop?.toString(),
                    handSize = details.handSize,
                    isMyTurn = details.phase == Phase.PLAY,
                    localMove = move.text,
                    bestOpeningPoints = details.bestOpeningPoints,
                    canOpen = details.canOpen,
                    openingPlanText = details.openingPlan?.sets?.joinToString(" + "),
                    bestSetsText = details.bestSets.takeIf { it.isNotEmpty() }?.joinToString(" · "),
                    potential = details.potential,
                    drawGain = details.drawGain,
                    discardHistory = history,
                    readyToDraw = details.phase == Phase.DRAW,
                    allowWrap131 = engine.config.allowWrap131,
                    maxJokersInGroup = engine.config.maxJokersInGroup,
                )
                val response = AiAdvisor(settings).getStrategicMove(ctx)
                val agrees = AiMoveValidator.agreesWith(response.action, move.kind, analysis.discard, discardTop)
                if (agrees && response.reasoning.isNotBlank()) {
                    postAiLine(generation, move.text, "AI · ${response.reasoning}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postAiLine(generation, move.text, "AI · ${e.message.orEmpty().take(120)}")
            }
        }
    }

    private fun postAiLine(generation: Int, move: String?, line: String) {
        moveHandler.post {
            if (isRunning && generation == analysisGeneration.get() && lastPanelModel?.bigMove == move) {
                val updated = lastPanelModel?.copy(aiLine = line) ?: return@post
                lastPanelModel = updated
                overlay?.updatePanel(updated)
            }
        }
    }

    private fun resetTable() {
        turnTracker.reset()
        opened = false
        lastSeenCount = 0
        emptySinceMs = null
        lastAction = null
        lastDiscard = null
        visibleDiscard = null
        offeredDiscard = null
        requiredPlacement = null
        expectedPlacement = null
        discardHistory.clear()
        cachedIndicator = null
        pendingIndicator = null
        lastFrameKey = null
        retryReading = false
        lastHandImage = null
        clearAiCache()
    }

    private fun invalidateInput() {
        inputGeneration.incrementAndGet()
        latestFrame = null
        clearAiCache()
    }

    private fun clearAiCache() {
        analysisGeneration.incrementAndGet()
        lastAiAdvice = null
    }

    private fun updatePanelNoProfileOnce() {
        if (noProfileShown) return
        noProfileShown = true
        val model = if (profileSizeMismatch) {
            OverlayController.PanelModel(
                "Ekran boyutu değişti",
                "Oyun açıkken bu ekran boyutu için kurulumu yeniden yap.",
                needsSetup = true,
            )
        } else {
            OverlayController.PanelModel(
                "Oyun kurulumu gerekli",
                "Oyun açıkken kurulumu başlat ve el bölgesini kaydet.",
                needsSetup = true,
            )
        }
        publish(model, emptyList(), "101", analysisGeneration.get())
    }

    private fun loadProfileIfNeeded(force: Boolean) {
        val rev = ProfileStore.revision(this)
        val width = screenWidth
        val height = screenHeight
        if (!force && rev == profileRev && width == loadedWidth && height == loadedHeight) return

        val loaded = ProfileStore.activeProfile(this)
        profileSizeMismatch = loaded != null && loaded.screenW > 0 && loaded.screenH > 0 &&
            width > 0 && height > 0 && (loaded.screenW != width || loaded.screenH != height)
        profile = loaded.takeUnless { profileSizeMismatch }
        profileRev = rev
        loadedWidth = width
        loadedHeight = height
        invalidateInput()
        noProfileShown = false
        if (profile?.handRegion != null) {
            if (isRunning && !autoWatch) showReading("Takip duraklatıldı", "Tek kare tarayabilir veya takibi açabilirsin.")
        }
    }

    // ------------------------------------------------------------ notification

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(com.okey101.assistant.R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        channel.setShowBadge(false)
        notificationManager.createNotificationChannel(channel)
    }

    private fun startForegroundCompat() {
        val notif = buildNotification("İzliyor")
        if (Build.VERSION.SDK_INT >= 29) {
            ServiceCompat.startForeground(
                this, NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val calibIntent = PendingIntent.getService(
            this, 1,
            Intent(this, AssistantService::class.java)
                .setAction(ACTION_CAPTURE_CALIBRATION)
                .putExtra(EXTRA_AUTO_SETUP, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this, 2,
            Intent(this, AssistantService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(getString(com.okey101.assistant.R.string.notif_title))
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Kalibre et", calibIntent)
            .addAction(0, "Durdur", stopIntent)
            .build()
    }

    private fun updateNotification(text: String) {
        val now = System.currentTimeMillis()
        if (text == lastNotifText && now - lastNotifAt < NOTIF_MIN_INTERVAL_MS) return
        lastNotifText = text
        lastNotifAt = now
        runCatching { notificationManager.notify(NOTIF_ID, buildNotification(text)) }
    }

    // ------------------------------------------------ kalibrasyon yakalama akışı

    private fun createCalibrationChannel() {
        val channel = NotificationChannel(
            CAL_CHANNEL_ID,
            "Kalibrasyon",
            NotificationManager.IMPORTANCE_HIGH,
        )
        channel.setShowBadge(true)
        notificationManager.createNotificationChannel(channel)
    }

    private fun beginCaptureCountdown(seconds: Int, autoSetup: Boolean) {
        if (!isRunning || captureCountdownActive || autoSetupInProgress || forceCalibrationFrame) return
        if (CalibrationSession.ready.value || CalibrationActivity.isOpen) return
        captureCountdownActive = true
        autoSetupRequested = autoSetup
        runCatching { notificationManager.cancel(CAL_NOTIF_ID) }
        tickCaptureCountdown(seconds)
    }

    private fun tickCaptureCountdown(remaining: Int) {
        if (!captureCountdownActive) return
        if (!isRunning || projection == null || imageReader == null) {
            captureCountdownActive = false
            return
        }
        if (remaining > 0) {
            updateNotification("Oyuna geç. Kurulum karesi ${remaining} sn sonra alınacak.")
            mainHandler.postDelayed({ tickCaptureCountdown(remaining - 1) }, 1000)
            return
        }
        captureCountdownActive = false
        if (CalibrationActivity.isOpen || MainActivity.isForeground) {
            val instruction = "Oyundayken panelden Oyun kurulumu’na dokun."
            overlay?.setPillText("Kurulumu oyunda aç")
            updateNotification(instruction)
            return
        }
        overlay?.setPillText("Kurulum karesi alınıyor")
        updateNotification("Kurulum karesi alınıyor")
        forceCalibrationFrame = true
        captureSignals.trySend(Unit)
    }

    /** Region suggestions stay in the draft until the wizard confirms and saves them. */
    private suspend fun suggestCalibration(frame: PixelImage): CalibrationSession.Draft {
        val rack = HandStripFinder.findRack(frame)
        val settings = AiSettings.load(this)
        if (rack == null || settings.apiKey.isBlank()) return CalibrationSession.Draft(frame, rack)
        val proposal = try {
            AiAdvisor(settings).detectRegions(frame)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportError("Kurulumda AI bölge önerisi", e)
            return CalibrationSession.Draft(frame, rack)
        }
        return CalibrationSession.Draft(
            frame, rack,
            proposal.indicator?.takeIf { validSuggestion(it, frame, rack.bounds) },
            proposal.discard?.takeIf { validSuggestion(it, frame, rack.bounds) },
        )
    }

    private fun validSuggestion(region: PixelRect, frame: PixelImage, hand: PixelRect): Boolean =
        region.width in 20..(frame.width / 3) && region.height in 20..(frame.height / 5) &&
            region.x >= 0 && region.y >= 0 && region.right <= frame.width && region.bottom <= frame.height &&
            (region.right <= hand.x || region.x >= hand.right || region.bottom <= hand.y || region.y >= hand.bottom)

    private fun notifyCalibrationReady() {
        val intent = PendingIntent.getActivity(
            this, 3,
            Intent(this, CalibrationActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notif = NotificationCompat.Builder(this, CAL_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Kurulum karesi hazır")
            .setContentText("Bölgeleri görmek ve onaylamak için dokun.")
            .setContentIntent(intent)
            .setAutoCancel(true)
            .build()
        runCatching { notificationManager.notify(CAL_NOTIF_ID, notif) }
        updateNotification("Kurulum karesi hazır. Panelden veya ana ekrandan devam et.")
    }

    // ------------------------------------------------------------ AI (hibrit)

    private fun runAiSecondOpinion() {
        val model = lastPanelModel ?: return
        val generation = analysisGeneration.get()
        val snapshot = lastHandImage
        if (snapshot == null) {
            postAiLine(generation, model.bigMove, "AI · Önce oyun elini tara.")
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (lastAiCallAt != 0L && now - lastAiCallAt < AI_COOLDOWN_MS) {
            val seconds = ((AI_COOLDOWN_MS - (now - lastAiCallAt)) / 1000).coerceAtLeast(1)
            postAiLine(generation, model.bigMove, "AI · $seconds saniye sonra yeniden dene.")
            return
        }
        val settings = AiSettings.load(this)
        if (settings.apiKey.isBlank()) {
            postAiLine(generation, model.bigMove, "AI · Anahtarı ana ekrandaki AI ayarlarına ekle.")
            return
        }
        lastAiCallAt = now
        postAiLine(generation, model.bigMove, "AI · İkinci okuma sürüyor…")
        scope.launch {
            try {
                val ai = AiAdvisor(settings).describeTiles(snapshot.crop).map { it?.toString() ?: "?" }
                val local = snapshot.readings.map { it?.toString() ?: "?" }
                val result = if (ai == local) {
                    "AI · Okuma aynı (${ai.size} taş)."
                } else {
                    val differences = (0 until maxOf(ai.size, local.size)).mapNotNull { i ->
                        val l = local.getOrNull(i)
                        val a = ai.getOrNull(i)
                        if (l != a) "#${i + 1} ${l ?: "?"}→${a ?: "?"}" else null
                    }
                    "AI · Yerel ${local.size} / ikinci okuma ${ai.size} · " + differences.take(6).joinToString(" ")
                }
                postAiLine(generation, model.bigMove, result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postAiLine(generation, model.bigMove, "AI · ${e.message.orEmpty().take(120)}")
            }
        }
    }
}

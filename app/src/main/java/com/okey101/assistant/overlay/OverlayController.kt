package com.okey101.assistant.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.okey101.assistant.vision.PixelRect
import kotlin.math.abs

class OverlayController(private val context: Context, private val listener: Listener) {
    interface Listener {
        fun onAnalyzeNow()
        fun onAutoToggled(enabled: Boolean)
        fun onOpenedToggled(isOpened: Boolean)
        fun onAiCheck()
        fun onCalibrate(automatic: Boolean)
        fun onStopService()
    }

    data class MarkerSpec(val screenRect: Rect, val label: String, val colorArgb: Int)

    private enum class MarkerPlacement { ABOVE, BELOW, ON_TILE }
    private data class MarkerAnnotation(val spec: MarkerSpec, val bounds: Rect, val placement: MarkerPlacement)

    data class PanelModel(
        val statusLine: String,
        val handLine: String,
        val suggestions: List<String> = emptyList(),
        val aiLine: String? = null,
        val bigMove: String? = null,
        val bigMoveColor: Int = 0xFFFFDD82.toInt(),
        val moveDetail: String? = null,
        val lastAction: String? = null,
        val needsSetup: Boolean = false,
    )

    private val wm = context.getSystemService(WindowManager::class.java)
    private var pillAdded = false
    private var panelAdded = false
    private var markersAdded = false
    private var autoWatch = true
    private var opened = false
    private var hideChromeForCapture = false
    private var hidePanelForCapture = false
    private var compactMoveWhileMasked = false
    private var compactPanel = false
    private var panelHeightCap: Int? = null
    private var pillCaption = "101"
    private var calibrationReady = false
    private var panelNeedsSetup = false
    private var currentMove: String? = null
    private var currentMoveColor = Color.WHITE
    private var hideMarkersForCapture = false
    private var markers = emptyList<MarkerSpec>()
    private var protectedRegions = emptyList<Rect>()
    private var markerBands = emptyList<Rect>()
    private class CleanCapture(val regions: List<Rect>)
    @Volatile private var cleanCapture: CleanCapture? = null

    internal fun cleanCaptureToken(regions: List<Rect>): Any? =
        cleanCapture?.takeIf { it.regions == regions }

    private fun invalidateCapturePosition() {
        cleanCapture = null
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()
    private val markerHeight: Int get() = dp(28)

    private val pillView = TextView(context).apply {
        text = "101"
        contentDescription = "Okey 101 hamle paneli"
        textSize = 14f
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        minHeight = dp(44)
        maxWidth = dp(220)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(13), 0, dp(13), 0)
        background = background(0xF2225437.toInt(), 22)
        setOnClickListener {
            if (calibrationReady) listener.onCalibrate(automatic = false)
            else if (panelAdded) hidePanel() else showPanel()
        }
    }

    private val pillParams = windowParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
        .apply { x = dp(10); y = dp(95) }
    private val panelParams = windowParams(dp(304), WindowManager.LayoutParams.WRAP_CONTENT)
    private val markerParams = windowParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        .apply {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            // Android 12+ uses the window alpha, before accounting for per-pixel transparency.
            alpha = 0.72f
        }

    private val markerView = MarkerView(context).apply { visibility = View.INVISIBLE }
    private val statusView = textView(0xFFB7D9C3.toInt(), 13f, bold = true)
    private val handView = textView(0xFFBFCFC7.toInt(), 13f)
    private val moveView = textView(Color.WHITE, 28f, bold = true)
    private val moveDetailView = textView(0xFFE6F4EA.toInt(), 15f)
    private val historyView = textView(0xFFACBFB3.toInt(), 12f)
    private val suggestionView = textView(0xFFCCDDD2.toInt(), 13f)
    private val aiView = textView(0xFFBBDBF4.toInt(), 13f)
    private val moveCard = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = background(0xFF245239.toInt(), 12)
        setPadding(dp(11), dp(10), dp(11), dp(10))
        addView(moveView)
        addView(moveDetailView)
        visibility = View.GONE
    }
    private val setup = button("Oyun kurulumu") { listener.onCalibrate(automatic = true) }.apply { visibility = View.GONE }
    private val auto = button("") { listener.onAutoToggled(!autoWatch) }
    private val openedButton = button("") { listener.onOpenedToggled(!opened) }
    private val details = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
    }

    private val panelScroll = object : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val available = safeBounds().height()
            val cap = (panelHeightCap ?: defaultPanelCap(available)).coerceAtMost(available)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST))
        }
    }

    init {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = background(0xFA12271D.toInt(), 16, 0xFF37624A.toInt())
            setPadding(dp(11), dp(3), dp(11), dp(7))
        }
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val title = textView(0xFFE1EFE6.toInt(), 14f, bold = true).apply { text = "Okey 101" }
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(button("Kapat", ::hidePanel))
        root.addView(header)
        root.addView(statusView, rowSpacing(3))
        root.addView(moveCard, rowSpacing(6))
        root.addView(handView, rowSpacing(7))
        root.addView(historyView, rowSpacing(4))
        root.addView(setup, rowSpacing(4))
        val options = button("Ayarlar ve ayrıntılar") {
            details.visibility = if (details.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        root.addView(options, rowSpacing(4))
        details.addView(suggestionView)
        details.addView(aiView, rowSpacing(4))
        details.addView(button("Şimdi analiz et") { listener.onAnalyzeNow() })
        details.addView(button("Elle kurulum · Sıra işareti") { listener.onCalibrate(automatic = false) })
        details.addView(button("Otomatik kurulum") { listener.onCalibrate(automatic = true) })
        details.addView(auto)
        details.addView(openedButton)
        details.addView(button("AI ile doğrula") { listener.onAiCheck() })
        details.addView(button("İzlemeyi durdur") { listener.onStopService() })
        root.addView(details)
        panelScroll.addView(root)
        panelScroll.addOnLayoutChangeListener { view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val widthChanged = right - left != oldRight - oldLeft
            val heightChanged = bottom - top != oldBottom - oldTop
            if (widthChanged || (heightChanged && bottom - top > (panelHeightCap ?: 0))) {
                invalidateCapturePosition()
                if (panelHeightCap == null) view.post { placePanel() }
            }
        }
        pillView.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) invalidateCapturePosition()
        }
        setPanelButtonLabels(autoWatch, opened)
        attachPillDrag()
    }

    fun show(): Boolean {
        if (!pillAdded) pillAdded = runCatching { wm.addView(pillView, pillParams) }.isSuccess
        if (pillAdded && !markersAdded) markersAdded = runCatching { wm.addView(markerView, markerParams) }.isSuccess
        return pillAdded
    }

    fun close() {
        invalidateCapturePosition()
        hidePanel()
        if (markersAdded) runCatching { wm.removeView(markerView) }
        if (pillAdded) runCatching { wm.removeView(pillView) }
        markersAdded = false
        pillAdded = false
    }

    fun setPillText(text: String) {
        pillCaption = text
        refreshPill()
    }

    fun setCalibrationReady(ready: Boolean) {
        if (calibrationReady == ready) return
        calibrationReady = ready
        setup.text = if (ready) "Kurulum karesini aç" else "Oyun kurulumu"
        setup.visibility = if (ready || panelNeedsSetup) View.VISIBLE else View.GONE
        refreshPill()
    }

    private fun refreshPill() {
        val move = currentMove.takeIf { !panelAdded || compactMoveWhileMasked || compactPanel }
        val text = if (calibrationReady) "Kurulum karesini aç" else move ?: pillCaption
        val color = if (move == null) Color.WHITE else currentMoveColor
        if (pillView.text != text) {
            pillView.text = text
            pillView.contentDescription = when {
                calibrationReady -> text
                move == null -> "Okey 101 hamle paneli"
                else -> "$move. Okey 101 hamle paneli"
            }
        }
        if (pillView.currentTextColor != color) pillView.setTextColor(color)
    }

    fun updatePanel(model: PanelModel) {
        currentMove = model.bigMove
        currentMoveColor = model.bigMoveColor
        refreshPill()
        if (statusView.text != model.statusLine) statusView.text = model.statusLine
        handView.showText(model.handLine)
        historyView.showText(model.lastAction)
        suggestionView.showText(model.suggestions.joinToString("\n"))
        aiView.showText(model.aiLine)
        moveView.showText(model.bigMove)
        if (moveView.currentTextColor != model.bigMoveColor) moveView.setTextColor(model.bigMoveColor)
        moveDetailView.showText(model.moveDetail)
        moveCard.visibility = if (model.bigMove == null) View.GONE else View.VISIBLE
        panelNeedsSetup = model.needsSetup
        setup.visibility = if (calibrationReady || panelNeedsSetup) View.VISIBLE else View.GONE
    }

    fun setMarkers(specs: List<MarkerSpec>) {
        if (markers == specs) return
        markers = specs
        layoutMarkers()
    }

    private fun layoutMarkers() {
        val screen = safeBounds()
        val result = ArrayList<MarkerAnnotation>(markers.size)
        for (marker in markers) {
            val tile = marker.screenRect
            val blockers = protectedRegions.filter { Rect.intersects(it, tile) }
            val width = minOf(tile.width(), dp(48), screen.width())
            val height = markerHeight
            val left = (tile.centerX() - width / 2).coerceIn(screen.left, screen.right - width)
            val top = minOf(tile.top, blockers.minOfOrNull { it.top } ?: tile.top) - dp(2)
            val bottom = maxOf(tile.bottom, blockers.maxOfOrNull { it.bottom } ?: tile.bottom) + dp(2)
            val above = MarkerAnnotation(marker, Rect(left, top - height, left + width, top), MarkerPlacement.ABOVE)
            val below = MarkerAnnotation(marker, Rect(left, bottom, left + width, bottom + height), MarkerPlacement.BELOW)
            val candidates = if (tile.centerY() - top <= bottom - tile.centerY()) listOf(above, below) else listOf(below, above)
            result += candidates.firstOrNull { note ->
                screen.contains(note.bounds) && protectedRegions.none { Rect.intersects(it, note.bounds) } &&
                    result.none { Rect.intersects(it.bounds, note.bounds) }
            } ?: MarkerAnnotation(marker, tile, MarkerPlacement.ON_TILE)
        }
        if (result.any { marker -> protectedRegions.any { Rect.intersects(marker.bounds, it) } }) {
            invalidateCapturePosition()
        }
        markerView.specs = result
        markerBands = result.groupBy { it.bounds.top to it.bounds.bottom }.values.map { band ->
            Rect(band.minOf { it.bounds.left }, band.first().bounds.top,
                band.maxOf { it.bounds.right }, band.first().bounds.bottom)
        }
        markerView.visibility = if (result.isNotEmpty() && !hideMarkersForCapture) View.VISIBLE else View.INVISIBLE
        markerView.invalidate()
        if (panelAdded) placePanel()
    }

    fun setPanelButtonLabels(auto: Boolean, isOpened: Boolean) {
        autoWatch = auto
        opened = isOpened
        val autoLabel = if (autoWatch) "Otomatik analiz açık" else "Otomatik analizi aç"
        val openedLabel = if (opened) "Açtım ✓" else "Açtım olarak işaretle"
        if (this.auto.text != autoLabel) this.auto.text = autoLabel
        if (openedButton.text != openedLabel) openedButton.text = openedLabel
    }

    /**
     * A clean capture may outlive a text update if the entire space that the window
     * can occupy remains outside the regions being read.
     */
    private fun fitsOutsideCapture(view: View, width: Int, height: Int, regions: List<Rect>): Boolean {
        if (!view.isLaidOut || view.isLayoutRequested || view.width !in 1..width || view.height !in 1..height) {
            return false
        }
        val point = IntArray(2)
        view.getLocationOnScreen(point)
        val bounds = Rect(point[0], point[1], point[0] + width, point[1] + height)
        return safeBounds().contains(bounds) && regions.none { Rect.intersects(bounds, it) }
    }

    /** Called on the main thread. Hide only windows that can contaminate the areas under analysis. */
    fun beginCapture(regions: List<Rect>, fullFrame: Boolean): Boolean {
        if (!fullFrame && regions != protectedRegions) {
            invalidateCapturePosition()
            protectedRegions = regions
            if (markers.isNotEmpty()) layoutMarkers() else if (panelAdded) placePanel()
        }
        fun overlaps(view: View, width: Int = view.width): Boolean {
            if (!view.isShown || view.width <= 0 || view.height <= 0) return false
            if (fullFrame) return true
            val point = IntArray(2)
            view.getLocationOnScreen(point)
            val bounds = Rect(point[0], point[1], point[0] + width, point[1] + view.height)
            return regions.any { Rect.intersects(bounds, it) }
        }
        val hidePill = pillAdded && overlaps(pillView)
        val hidePanel = panelAdded && overlaps(panelScroll)
        hidePanelForCapture = hidePanel
        hideChromeForCapture = hidePill || hidePanel
        compactMoveWhileMasked = hidePanel && !fullFrame && pillAdded && !hidePill &&
            !overlaps(pillView, maxOf(pillView.width, pillView.maxWidth))
        if (compactMoveWhileMasked) refreshPill()
        hideMarkersForCapture = markerView.specs.isNotEmpty() &&
            (fullFrame || markerView.specs.any { marker -> regions.any { Rect.intersects(marker.bounds, it) } })
        if (hidePill) pillView.visibility = View.INVISIBLE
        if (hidePanel) panelScroll.visibility = View.INVISIBLE
        if (hideMarkersForCapture) markerView.visibility = View.INVISIBLE
        val masked = hideChromeForCapture || hideMarkersForCapture
        if (!masked && !fullFrame &&
            (!pillAdded || fitsOutsideCapture(pillView, pillView.maxWidth, pillView.height, regions)) &&
            (!panelAdded || compactPanel ||
                fitsOutsideCapture(panelScroll, panelParams.width, panelHeightCap ?: 0, regions))
        ) {
            if (cleanCapture?.regions != regions) cleanCapture = CleanCapture(regions.toList())
        } else invalidateCapturePosition()
        return masked
    }

    fun endCapture() {
        if (hideChromeForCapture) {
            pillView.visibility = View.VISIBLE
            panelScroll.visibility = if (compactPanel) View.INVISIBLE else View.VISIBLE
        }
        if (hideMarkersForCapture) markerView.visibility = if (markers.isEmpty()) View.INVISIBLE else View.VISIBLE
        hideChromeForCapture = false
        hidePanelForCapture = false
        hideMarkersForCapture = false
        if (compactMoveWhileMasked) {
            compactMoveWhileMasked = false
            refreshPill()
        }
    }

    private fun showPanel() {
        if (panelAdded) return
        invalidateCapturePosition()
        setPosition()
        panelAdded = runCatching { wm.addView(panelScroll, panelParams) }.isSuccess
        if (panelAdded) panelScroll.post { placePanel() }
        refreshPill()
    }

    private fun hidePanel() {
        if (!panelAdded) return
        invalidateCapturePosition()
        runCatching { wm.removeView(panelScroll) }
        panelAdded = false
        compactPanel = false
        refreshPill()
    }

    private fun placePanel() {
        if (!panelAdded) return
        val oldX = panelParams.x
        val oldY = panelParams.y
        val oldWidth = panelParams.width
        setPosition()
        if (oldX != panelParams.x || oldY != panelParams.y || oldWidth != panelParams.width) {
            invalidateCapturePosition()
            runCatching { wm.updateViewLayout(panelScroll, panelParams) }
        }
    }

    private fun setPosition() {
        val screen = safeBounds()
        if (screen.width() <= 0 || screen.height() <= 0) return
        val width = minOf(dp(304), screen.width())
        val preferredHeight = defaultPanelCap(screen.height())
        val minimumHeight = minOf(dp(132), preferredHeight)
        val anchor = preferredPanelAnchor(screen, preferredHeight)
        val reserved = (protectedRegions + markerBands).map { area ->
            PixelRect(area.left - dp(2), area.top - dp(2), area.width() + dp(4), area.height() + dp(4))
        }
        val bounds = PixelRect(screen.left, screen.top, screen.width(), screen.height())
        val narrowWidth = minOf(width, dp(232))
        fun findSpace(areas: List<PixelRect>) =
            OverlayPlacement.fit(bounds, areas, width, preferredHeight, minimumHeight, anchor.x, anchor.y)
                ?: OverlayPlacement.fit(bounds, areas, narrowWidth, preferredHeight, minimumHeight, anchor.x, anchor.y)

        // The first capture region is the rack. Leave room for its labels before a move arrives.
        val rack = protectedRegions.firstOrNull()
        val stableFit = rack?.let {
            val verticalPad = markerHeight + dp(2) * 2
            val rackWithLabels = PixelRect(
                it.left - dp(2), it.top - verticalPad, it.width() + dp(4), it.height() + verticalPad * 2,
            )
            findSpace(reserved + rackWithLabels)
        }
        val fit = stableFit ?: findSpace(reserved)
        val newCompact = fit == null && markerBands.isNotEmpty()
        val cap = fit?.height
        if (panelHeightCap != cap || compactPanel != newCompact) {
            invalidateCapturePosition()
            panelHeightCap = cap
            compactPanel = newCompact
            panelScroll.visibility = if (compactPanel || hidePanelForCapture) View.INVISIBLE else View.VISIBLE
            panelScroll.requestLayout()
            refreshPill()
        }
        panelParams.width = fit?.width ?: width
        panelParams.x = fit?.x ?: anchor.x.coerceIn(screen.left, screen.right - width)
        panelParams.y = fit?.y ?: anchor.y.coerceIn(screen.top, screen.bottom - preferredHeight)
    }

    private data class Point(val x: Int, val y: Int)

    private fun defaultPanelCap(height: Int): Int =
        (height * 0.62f).toInt().coerceAtLeast(dp(110)).coerceAtMost(height)

    private fun preferredPanelAnchor(screen: Rect, height: Int): Point =
        Point(pillParams.x, (pillParams.y + dp(48)).coerceIn(screen.top, screen.bottom - height))

    @SuppressLint("ClickableViewAccessibility")
    private fun attachPillDrag() {
        var downX = 0f
        var downY = 0f
        var x = 0
        var y = 0
        var dragged = false
        pillView.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    x = pillParams.x; y = pillParams.y
                    dragged = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > dp(5) || abs(dy) > dp(5)) dragged = true
                    if (dragged) {
                        invalidateCapturePosition()
                        val screen = safeBounds()
                        pillParams.x = (x + dx).coerceIn(screen.left, (screen.right - view.width).coerceAtLeast(screen.left))
                        pillParams.y = (y + dy).coerceIn(screen.top, (screen.bottom - view.height).coerceAtLeast(screen.top))
                        runCatching { wm.updateViewLayout(pillView, pillParams) }
                        placePanel()
                    }
                }
                MotionEvent.ACTION_UP -> if (!dragged) view.performClick()
            }
            true
        }
    }

    private fun safeBounds(): Rect {
        val pad = dp(7)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = wm.maximumWindowMetrics
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            return Rect(bars.left + pad, bars.top + pad,
                metrics.bounds.width() - bars.right - pad, metrics.bounds.height() - bars.bottom - pad)
        }
        val metrics = context.resources.displayMetrics
        return Rect(pad, pad, metrics.widthPixels - pad, metrics.heightPixels - pad)
    }

    @SuppressLint("RtlHardcoded")
    private fun windowParams(width: Int, height: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.LEFT }

    private fun background(color: Int, radius: Int, outline: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (outline != null) setStroke(dp(1), outline)
    }

    private fun button(label: String, action: () -> Unit) = Button(context).apply {
        text = label
        isAllCaps = false
        textSize = 12f
        minHeight = dp(44)
        minimumHeight = dp(44)
        setOnClickListener { action() }
    }

    private fun textView(color: Int, size: Float, bold: Boolean = false) = TextView(context).apply {
        setTextColor(color)
        textSize = size
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun TextView.showText(value: String?) {
        if (text != value.orEmpty()) text = value.orEmpty()
        visibility = if (value.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    private fun rowSpacing(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    private class MarkerView(context: Context) : View(context) {
        var specs: List<MarkerAnnotation> = emptyList()
        private val offset = IntArray(2)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 6f }
        private val arrow = Path()
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
        }

        override fun onDraw(canvas: Canvas) {
            getLocationOnScreen(offset)
            canvas.save()
            canvas.translate(-offset[0].toFloat(), -offset[1].toFloat())
            for (marker in specs) {
                val bounds = marker.bounds
                val center = bounds.exactCenterX()
                stroke.color = marker.spec.colorArgb
                label.color = marker.spec.colorArgb
                canvas.save()
                canvas.clipRect(bounds)
                if (marker.placement == MarkerPlacement.ON_TILE) {
                    canvas.drawRect(bounds, stroke)
                    canvas.drawText(marker.spec.label, center, bounds.top + 32f, label)
                } else {
                    val pointsDown = marker.placement == MarkerPlacement.ABOVE
                    val tip = if (pointsDown) bounds.bottom - 1f else bounds.top + 1f
                    val base = if (pointsDown) tip - 10f else tip + 10f
                    arrow.reset()
                    arrow.moveTo(center, tip)
                    arrow.lineTo(center - 8f, base)
                    arrow.lineTo(center + 8f, base)
                    arrow.close()
                    canvas.drawPath(arrow, label)
                    val baseline = if (pointsDown) base - 4f else bounds.bottom - 4f
                    canvas.drawText(marker.spec.label, center, baseline, label)
                }
                canvas.restore()
            }
            canvas.restore()
        }
    }
}

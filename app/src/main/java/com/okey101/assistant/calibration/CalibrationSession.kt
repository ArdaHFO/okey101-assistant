package com.okey101.assistant.calibration

import android.content.Context
import com.okey101.assistant.vision.HandStripFinder
import com.okey101.assistant.vision.PixelImage
import com.okey101.assistant.vision.PixelRect
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Owns one transient screen capture until the user opens or cancels setup. */
internal object CalibrationSession {
    data class Draft(
        val frame: PixelImage,
        val rack: HandStripFinder.Rack? = null,
        val indicator: PixelRect? = null,
        val discard: PixelRect? = null,
    )

    private var draft: Draft? = null
    private val readiness = MutableStateFlow(false)
    val ready = readiness.asStateFlow()

    @Synchronized
    fun prepare(value: Draft) {
        draft = value
        readiness.value = true
    }

    @Synchronized
    fun take(): Draft? {
        val value = draft
        clear()
        return value
    }

    @Synchronized
    fun clear() {
        draft = null
        readiness.value = false
    }

    fun removeLegacyCapture(context: Context) {
        File(context.cacheDir, "calibration_frame.jpg").delete()
    }
}

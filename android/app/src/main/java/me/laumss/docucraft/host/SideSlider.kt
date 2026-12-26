package me.laumss.docucraft.host

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Surface
import java.io.File
import kotlin.math.abs
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.PluginIdentity

/** Read the side sliders for quick page turns and continuous scrubbing. */
class SideSlider(
    private val ctx: Context,
    private val rotation: () -> Int,
    private val listener: Listener,
) {
    interface Listener {
        /** Quick swipe direction is +1 for next and -1 for previous. */
        fun onTurn(step: Int)
        /** Begin scrubbing at [pos] after a hold and move, or on touch-down when resuming. */
        fun onScrubStart(pos: Int)
        fun onScrubMove(pos: Int)
        /** End single-finger tracking on lift or when a second finger lands. */
        fun onScrubEnd()
    }

    companion object {
        private const val TAG = "DocuCraftSlider"
        const val SIDE_LEFT = 1
        const val SIDE_RIGHT = 2

        /** Slider coordinates range from 0 to LENGTH. */
        const val LENGTH = 240

        private const val DIR_28 = "/sys/devices/platform/fe5d0000.i2c/i2c-4/4-0028/"
        private const val DIR_38 = "/sys/devices/platform/fe5d0000.i2c/i2c-4/4-0038/"
        private const val PROBE_28 = "/sys/bus/i2c/devices/4-0028/l_x"
        private const val LEFT_FILE = "l_x"
        private const val RIGHT_FILE = "r_x"

        private const val SLIP_OFFSET = 2
        // Use half the reader's 400 ms hold delay.
        private const val LONG_PRESS_MS = 200L
        private const val SCRUB_START = 20
        // A large jump between samples can mean the finger lifted and landed again.
        private const val SCRUB_JUMP = 50
        private const val IDLE_POLL_MS = 100L
        private const val ZERO_DEBOUNCE = 2
        private const val TAP_GUARD_MS = 800L

        private val PROVIDER_TABLES = arrayOf(
            "varchar", "int", "integer", "long", "float", "boolean", "string", "text", "settings",
        )

        /** The host maps keys 300/301 to one slider and 309/310 to the other. */
        fun isSliderKey(keyCode: Int): Boolean = keyCode in 300..301 || keyCode in 309..310
    }

    private class SideState {
        var active = false
        var downPos = -1
        var lastPos = -1
        var downAt = 0L
        var slide = false
        var two = false
        // Start tracking after the finger holds for LONG_PRESS_MS and then moves far enough.
        var held = false
        var scrub = false
        var zeros = 0

        fun reset() {
            active = false
            downPos = -1
            lastPos = -1
            downAt = 0L
            slide = false
            two = false
            held = false
            scrub = false
            zeros = 0
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val inverted = Build.BOARD == "A5X2"
    @Volatile private var token = 0
    @Volatile private var running = false
    // Side as seen by the user (1 left, 2 right), determined when polling starts.
    @Volatile private var preferredSide = SIDE_RIGHT
    // Extend the tap guard on every sample and keep it active briefly after lift-off.
    @Volatile private var tapGuardUntil = 0L

    /** Stay active during scrubbing and the grace period for resuming it. */
    @Volatile var scrubSession = false

    /** Return the slider side as seen by the user ([SIDE_LEFT] or [SIDE_RIGHT]). */
    val side: Int get() = preferredSide

    /** Suppress accidental taps during slider gestures and briefly after lift-off. */
    fun blocksTap(): Boolean = SystemClock.uptimeMillis() < tapGuardUntil

    fun start() {
        if (running) return
        running = true
        val mine = ++token
        Thread({ pollLoop(mine) }, "hc-side-slider").apply { isDaemon = true }.start()
    }

    fun stop() {
        if (!running) return
        running = false
        token++
    }

    private fun pollLoop(mine: Int) {
        // Restore the plugin ID because threads created on the main thread can inherit another
        // plugin's identity.
        PluginIdentity.claim()
        val dir = when {
            File(PROBE_28).exists() -> DIR_28
            File(DIR_38 + LEFT_FILE).exists() -> DIR_38
            else -> {
                AppLog.i(TAG, "no side slider on ${Build.BOARD}")
                running = false
                return
            }
        }
        val activePollMs = if (dir == DIR_28) 50L else 30L
        preferredSide = readPreferredSide()
        AppLog.i(TAG, "started dir=$dir poll=${activePollMs}ms side=$preferredSide inverted=$inverted")
        val sides = arrayOf(SideState(), SideState())
        while (token == mine) {
            val left = poll(dir + LEFT_FILE, SIDE_LEFT, sides[0], mine)
            val right = poll(dir + RIGHT_FILE, SIDE_RIGHT, sides[1], mine)
            try {
                Thread.sleep(if (left || right) activePollMs else IDLE_POLL_MS)
            } catch (_: InterruptedException) {
                break
            }
        }
        AppLog.i(TAG, "stopped")
    }

    /** Read one slider. Return true while touched to increase the polling rate. */
    private fun poll(path: String, physicalSide: Int, s: SideState, mine: Int): Boolean {
        val positions = parsePositions(readSysfs(path))
        val now = SystemClock.uptimeMillis()
        if (positions == null) {
            s.zeros++
            if (s.zeros >= ZERO_DEBOUNCE && s.active) {
                when {
                    s.scrub -> {
                        val endPos = s.lastPos
                        post(mine) { scrubEnd(physicalSide, endPos) }
                    }
                    !s.two && !s.held && s.slide -> {
                        val distance = s.lastPos - s.downPos
                        post(mine) { turn(physicalSide, distance) }
                    }
                }
                s.reset()
            }
            return false
        }
        s.zeros = 0
        if (positions.size >= 2) {
            if (s.scrub) {
                val endPos = s.lastPos
                post(mine) { scrubEnd(physicalSide, endPos) }
            }
            s.scrub = false
            s.two = true
            s.active = true
            return true
        }
        if (s.two) return true
        val pos = positions[0]
        if (!s.active) {
            s.active = true
            s.downPos = pos
            s.lastPos = pos
            s.downAt = now
            if (scrubSession) {
                s.scrub = true
                post(mine) { scrubStart(physicalSide, pos) }
            }
            return true
        }
        if (s.scrub) {
            if (pos != s.lastPos) {
                val jumped = abs(pos - s.lastPos) > SCRUB_JUMP
                s.lastPos = pos
                tapGuardUntil = now + TAP_GUARD_MS
                if (jumped) post(mine) { scrubStart(physicalSide, pos) } else post(mine) { scrubMove(physicalSide, pos) }
            }
            return true
        }
        if (!s.held && !s.slide && abs(pos - s.downPos) <= SLIP_OFFSET && now - s.downAt >= LONG_PRESS_MS) {
            s.held = true
        }
        if (s.held && abs(pos - s.downPos) > SCRUB_START) {
            s.scrub = true
            s.lastPos = pos
            tapGuardUntil = now + TAP_GUARD_MS
            post(mine) { scrubStart(physicalSide, pos) }
            return true
        }
        if (s.slide || abs(pos - s.lastPos) > SLIP_OFFSET) {
            s.slide = true
            s.lastPos = pos
            tapGuardUntil = now + TAP_GUARD_MS
        }
        return true
    }

    private fun post(mine: Int, block: () -> Unit) {
        main.post { if (token == mine && running) block() }
    }

    // Slider files refer to physical sides. Reverse portrait swaps the user's left and right.
    private fun flipped(): Boolean = rotation() == Surface.ROTATION_180

    private fun isPreferred(physicalSide: Int): Boolean {
        val side = if (flipped()) SIDE_LEFT + SIDE_RIGHT - physicalSide else physicalSide
        return side == preferredSide
    }

    private fun userPos(pos: Int): Int = if (flipped()) LENGTH - pos else pos

    private fun turn(physicalSide: Int, distance: Int) {
        if (distance == 0) return
        val down = (distance > 0) != flipped()
        AppLog.i(TAG, "slide ${if (down) "down" else "up"} physical=$physicalSide dist=$distance " +
            "preferred=${isPreferred(physicalSide)}")
        if (!isPreferred(physicalSide)) return
        listener.onTurn(if (down) -1 else 1)
    }

    private fun scrubStart(physicalSide: Int, pos: Int) {
        if (!isPreferred(physicalSide)) return
        AppLog.i(TAG, "scrub start physical=$physicalSide pos=${userPos(pos)} session=$scrubSession")
        listener.onScrubStart(userPos(pos))
    }

    private fun scrubMove(physicalSide: Int, pos: Int) {
        if (isPreferred(physicalSide)) listener.onScrubMove(userPos(pos))
    }

    private fun scrubEnd(physicalSide: Int, pos: Int) {
        if (!isPreferred(physicalSide)) return
        AppLog.i(TAG, "scrub end physical=$physicalSide pos=${userPos(pos)}")
        listener.onScrubEnd()
    }

    private fun readSysfs(path: String): Long = try {
        File(path).bufferedReader().use { it.readLine()?.trim()?.toLongOrNull(16) ?: 0L }
    } catch (_: Exception) {
        0L
    }

    /** Each byte encodes a position, with zero indicating no contact. */
    private fun parsePositions(packed: Long): IntArray? {
        if (packed == 0L) return null
        val positions = ArrayList<Int>(2)
        var remaining = packed
        while (remaining > 0) {
            var pos = (remaining and 0xFF).toInt()
            if (pos > 0) {
                if (inverted) pos = LENGTH - pos
                positions.add(pos)
            }
            remaining = remaining shr 8
        }
        return if (positions.isEmpty()) null else positions.toIntArray()
    }

    /** Use the writing posture to select the slider opposite the writing hand. */
    private fun readPreferredSide(): Int {
        val posture = readSetting("writing_posture")?.toIntOrNull()
        if (posture != null) return if (posture < 4) SIDE_RIGHT else SIDE_LEFT
        return if (readSetting("hand_dominance") == "1") SIDE_RIGHT else SIDE_LEFT
    }

    private fun readSetting(key: String): String? {
        val resolver = ctx.contentResolver
        for (table in PROVIDER_TABLES) {
            try {
                val uri = Uri.parse("content://com.ratta.supernote.settings.provider/$table")
                resolver.query(uri, arrayOf("value"), "name = ?", arrayOf(key), null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex("value")
                        if (index >= 0 && !cursor.isNull(index)) return cursor.getString(index)
                    }
                }
            } catch (_: Exception) {
                continue // Firmware versions expose different settings tables.
            }
        }
        return runCatching { Settings.System.getString(resolver, key) }.getOrNull()
            ?: runCatching { Settings.Secure.getString(resolver, key) }.getOrNull()
            ?: runCatching { Settings.Global.getString(resolver, key) }.getOrNull()
    }
}

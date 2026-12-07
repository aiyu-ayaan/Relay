package com.aiyu.relay.feature.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Optional remote control while mirroring (D12, hard rule 4).
 *
 * Off by default: Android never auto-enables an [AccessibilityService]; the user
 * must explicitly turn it on in Android Accessibility settings. Input is accepted
 * only while [MirrorService] is actively streaming to that computer.
 */
class RelayControlService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Session.controlChanged(true)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) {
            instance = null
            Session.controlChanged(false)
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            Session.controlChanged(false)
        }
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    internal fun dispatch(input: ScreenInput) {
        main.post {
            runCatching {
                when (input) {
                    is ScreenInput.Tap -> performTap(input.x, input.y, input.ms)
                    is ScreenInput.Drag -> performDrag(input.x, input.y, input.x2, input.y2, input.ms)
                    is ScreenInput.Scroll -> performScroll(input.x, input.y, input.dx, input.dy)
                    is ScreenInput.Nav -> performNav(input.action)
                    is ScreenInput.Text -> performText(input.text)
                    is ScreenInput.Key -> performKey(input.key)
                }
            }
        }
    }

    private fun displaySize(): Pair<Float, Float> {
        val dm = getSystemService(DisplayManager::class.java)
        val d = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val bounds = createDisplayContext(d).getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        return bounds.width().toFloat().coerceAtLeast(1f) to bounds.height().toFloat().coerceAtLeast(1f)
    }

    private fun performTap(nx: Float, ny: Float, ms: Long) {
        val (w, h) = displaySize()
        val px = (nx * w).coerceIn(0f, w - 1f)
        val py = (ny * h).coerceIn(0f, h - 1f)
        val path = Path().apply { moveTo(px, py) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, ms))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun performDrag(nx1: Float, ny1: Float, nx2: Float, ny2: Float, ms: Long) {
        val (w, h) = displaySize()
        val x1 = (nx1 * w).coerceIn(0f, w - 1f)
        val y1 = (ny1 * h).coerceIn(0f, h - 1f)
        val x2 = (nx2 * w).coerceIn(0f, w - 1f)
        val y2 = (ny2 * h).coerceIn(0f, h - 1f)
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, ms))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun performScroll(nx: Float, ny: Float, ndx: Float, ndy: Float) {
        val x2 = (nx + ndx).coerceIn(0.02f, 0.98f)
        val y2 = (ny + ndy).coerceIn(0.02f, 0.98f)
        performDrag(nx, ny, x2, y2, SCROLL_MS)
    }

    private fun performNav(action: String) {
        val global = when (action) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            else -> return
        }
        performGlobalAction(global)
    }

    private fun performText(insert: String) {
        val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        if (!node.isEditable) return
        val current = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val (updated, cursor) = applyTextInsert(current, node.textSelectionStart, node.textSelectionEnd, insert)
        setNodeText(node, updated, cursor)
    }

    private fun performKey(key: String) {
        val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        if (!node.isEditable) return
        when (key) {
            "backspace" -> {
                val current = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
                val (updated, cursor) = applyBackspace(current, node.textSelectionStart, node.textSelectionEnd) ?: return
                setNodeText(node, updated, cursor)
            }
            "enter" -> {
                val ok = node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                if (!ok && node.isMultiLine) {
                    performText("\n")
                }
            }
        }
    }

    private fun setNodeText(node: AccessibilityNodeInfo, text: String, cursor: Int) {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            val pos = cursor.coerceIn(0, text.length)
            val sel = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, pos)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, pos)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
        }
    }

    companion object {
        private const val SCROLL_MS = 200L

        @Volatile
        internal var instance: RelayControlService? = null

        internal val active: Boolean
            get() = instance != null

        internal fun applyTextInsert(current: String, selStart: Int, selEnd: Int, insert: String): Pair<String, Int> {
            val start = if (selStart in 0..current.length) selStart else current.length
            val end = if (selEnd in start..current.length) selEnd else start
            val updated = buildString(current.length - (end - start) + insert.length) {
                append(current, 0, start)
                append(insert)
                append(current, end, current.length)
            }
            return updated to (start + insert.length)
        }

        internal fun applyBackspace(current: String, selStart: Int, selEnd: Int): Pair<String, Int>? {
            if (current.isEmpty()) return null
            val start = if (selStart in 0..current.length) selStart else current.length
            val end = if (selEnd in start..current.length) selEnd else start
            return if (end > start) {
                val updated = current.removeRange(start, end)
                updated to start
            } else if (start > 0) {
                val delStart = Character.offsetByCodePoints(current, start, -1)
                val updated = current.removeRange(delStart, start)
                updated to delStart
            } else {
                null
            }
        }
    }
}

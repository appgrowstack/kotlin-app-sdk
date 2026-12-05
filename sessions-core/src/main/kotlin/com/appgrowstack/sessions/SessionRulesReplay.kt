package com.appgrowstack.sessions

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

public data class SessionPixelRect(val x: Int, val y: Int, val w: Int, val h: Int)

public data class SessionPixelSize(val w: Int, val h: Int)

public data class SessionMaskPlan(val drop: Boolean, val rects: List<SessionPixelRect>, val reason: SessionBlankReason? = null)

public fun SessionRules.maskRects(scale: Double, image: SessionPixelSize, rects: List<SessionRect?>): SessionMaskPlan {
    if (rects.any { it == null || !(it.x.isFinite() && it.y.isFinite() && it.w.isFinite() && it.h.isFinite()) } || !scale.isFinite() || scale <= 0) {
        return SessionMaskPlan(true, emptyList(), SessionBlankReason.MASKING_FAILED)
    }
    val out = rects.filterNotNull().mapNotNull { r ->
        val left = max(0.0, floor(r.x * scale))
        val top = max(0.0, floor(r.y * scale))
        val right = min(image.w.toDouble(), ceil((r.x + r.w) * scale))
        val bottom = min(image.h.toDouble(), ceil((r.y + r.h) * scale))
        if (right <= left || bottom <= top) null
        else SessionPixelRect(left.toInt(), top.toInt(), (right - left).toInt(), (bottom - top).toInt())
    }
    return SessionMaskPlan(false, out)
}

public const val SESSION_MASK_BUDGET_MS: Double = 16.0

public fun SessionRules.maskRects(
    scale: Double,
    image: SessionPixelSize,
    budgetMs: Double = SESSION_MASK_BUDGET_MS,
    nowMs: () -> Double,
    find: () -> List<SessionRect?>,
): SessionMaskPlan {
    val dropped = SessionMaskPlan(true, emptyList(), SessionBlankReason.MASKING_FAILED)
    val started = nowMs()
    val plan = try {
        maskRects(scale, image, find())
    } catch (_: Throwable) {
        return dropped
    }
    return if (nowMs() - started > budgetMs) dropped else plan
}

public interface SessionMaskNode {
    public val shown: Boolean

    public val hidesWhole: Boolean

    public val bounds: SessionRect?

    public val children: List<SessionMaskNode>
}

public fun SessionRules.partsToHide(root: SessionMaskNode, limit: Int = 10_000): List<SessionRect?> {
    val parts = mutableListOf<SessionRect?>()
    var visited = 0
    var tooMany = false
    fun visit(node: SessionMaskNode) {
        visited++
        if (visited > limit) {
            tooMany = true
            return
        }
        if (!node.shown) return
        if (!node.hidesWhole) {
            node.children.forEach { visit(it) }
            return
        }
        val b = node.bounds
        if (b == null || !(b.x.isFinite() && b.y.isFinite() && b.w.isFinite() && b.h.isFinite())) {
            parts.add(null)
            return
        }
        if (b.w > 0 && b.h > 0) parts.add(b)
    }
    visit(root)
    if (tooMany) parts.add(null)
    return parts
}

public fun SessionRules.isPasswordInputType(inputType: Int): Boolean {
    val klass = inputType and INPUT_MASK_CLASS
    val variation = inputType and INPUT_MASK_VARIATION
    return when (klass) {
        INPUT_CLASS_TEXT -> variation == INPUT_TEXT_PASSWORD || variation == INPUT_TEXT_VISIBLE_PASSWORD || variation == INPUT_TEXT_WEB_PASSWORD
        INPUT_CLASS_NUMBER -> variation == INPUT_NUMBER_PASSWORD
        else -> false
    }
}

public fun SessionRules.isPasswordHint(hint: String): Boolean = hint == "password" || hint == "newPassword"

private const val INPUT_MASK_CLASS = 0x0000000f
private const val INPUT_MASK_VARIATION = 0x00000ff0
private const val INPUT_CLASS_TEXT = 0x00000001
private const val INPUT_CLASS_NUMBER = 0x00000002
private const val INPUT_TEXT_PASSWORD = 0x00000080
private const val INPUT_TEXT_VISIBLE_PASSWORD = 0x00000090
private const val INPUT_TEXT_WEB_PASSWORD = 0x000000e0
private const val INPUT_NUMBER_PASSWORD = 0x00000010

public fun SessionRules.frameFingerprint(luma: IntArray): String {
    require(luma.size == FINGERPRINT_COLUMNS * FINGERPRINT_ROWS) { "luma has ${FINGERPRINT_COLUMNS * FINGERPRINT_ROWS} cells" }
    val out = CharArray(luma.size)
    for (i in luma.indices) out[i] = HEX[(min(255, max(0, luma[i])) ushr 4)]
    return String(out)
}

public fun SessionRules.luma(argb: Int): Int {
    val r = argb ushr 16 and 0xff
    val g = argb ushr 8 and 0xff
    val b = argb and 0xff
    return (299 * r + 587 * g + 114 * b) / 1000
}

private val HEX = "0123456789abcdef".toCharArray()

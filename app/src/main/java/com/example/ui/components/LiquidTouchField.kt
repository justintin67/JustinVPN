package com.example.ui.components

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A bounded displacement field. Released contacts settle where they ended. */
internal class LiquidTouchField {
    private class Contact {
        var x = 0f
        var y = 0f
        var dx = 0f
        var dy = 0f
        var strength = 0f
        var speed = 0f
        var down = false
    }

    private val contacts = Array(4) { Contact() }
    private var active = -1
    private var next = 0
    var radius = 240f
    var reducedMotion = false
    val isSettling: Boolean get() = contacts.any { it.down || it.strength > 0.001f }

    fun follow(x: Float, y: Float) {
        if (!x.isFinite() || !y.isFinite()) return
        if (active < 0) {
            active = next
            next = (next + 1) % contacts.size
            contacts[active].apply {
                this.x = x; this.y = y
                dx = 0f; dy = 0f; strength = 0f; speed = 0f; down = true
            }
        }
        contacts[active].apply {
            dx = dx * 0.65f + (x - this.x).coerceIn(-radius * 0.12f, radius * 0.12f) * 0.35f
            dy = dy * 0.65f + (y - this.y).coerceIn(-radius * 0.12f, radius * 0.12f) * 0.35f
            this.x = x; this.y = y
            if (reducedMotion) strength = 1f
        }
    }

    fun release() {
        if (active < 0) return
        contacts[active].down = false
        if (reducedMotion) contacts[active].strength = 0f
        active = -1
    }

    fun advance(seconds: Float) {
        // Small substeps keep the spring stable after a slow frame or a lifecycle pause.
        var remaining = seconds.coerceIn(0f, 0.064f)
        while (remaining > 0f) {
            val dt = min(remaining, 0.008f)
            contacts.forEach { c ->
                val target = if (c.down) 1f else 0f
                val stiffness = if (c.down) 190f else 22f
                c.speed += ((target - c.strength) * stiffness - 2f * sqrt(stiffness) * c.speed) * dt
                c.strength = (c.strength + c.speed * dt).coerceIn(0f, 1f)
                c.dx *= exp(-dt * 5f); c.dy *= exp(-dt * 5f)
                if (!c.down && c.strength < 0.001f) { c.strength = 0f; c.speed = 0f }
            }
            remaining -= dt
        }
    }

    fun displace(x: Float, y: Float, out: FloatArray, index: Int) {
        var dx = 0f
        var dy = 0f
        if (!reducedMotion) contacts.forEach { c ->
            if (c.strength > 0.001f) {
                val ux = (x - c.x) / radius
                val uy = (y - c.y) / radius
                val falloff = exp(-(ux * ux + uy * uy) * 1.9f) * c.strength
                // The material moves away from contact. Drag adds a small directional shear.
                dx += (ux * radius * 0.30f + c.dx * 1.8f) * falloff
                dy += (uy * radius * 0.30f + c.dy * 1.8f) * falloff
            }
        }
        out[index] = x + dx.coerceIn(-radius * 0.28f, radius * 0.28f)
        out[index + 1] = y + dy.coerceIn(-radius * 0.28f, radius * 0.28f)
    }

    fun influence(left: Float, top: Float, width: Float, height: Float): Float {
        var result = 0f
        contacts.forEach { c ->
            val dx = max(max(left - c.x, c.x - left - width), 0f)
            val dy = max(max(top - c.y, c.y - top - height), 0f)
            val distance = (dx * dx + dy * dy) / (radius * radius * 0.18f)
            result = max(result, c.strength * exp(-distance))
        }
        return result
    }
}

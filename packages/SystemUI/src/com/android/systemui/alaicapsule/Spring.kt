package com.android.systemui.alaicapsule

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min

/**
 * Damped spring described the way designers do: [response] is the period in seconds,
 * [bounce] goes from 0 (no overshoot) towards 1 (never settles).
 */
class Spring(
    start: Float,
    private var response: Float = 0.42f,
    private var bounce: Float = 0.2f,
    private val epsilon: Float = 0.001f,
) {
    var value = start
        private set
    var target = start
        private set
    var velocity = 0f
        private set

    val atRest get() = value == target && velocity == 0f

    fun to(target: Float, response: Float = this.response, bounce: Float = this.bounce) {
        this.target = target
        this.response = response
        this.bounce = bounce
    }

    fun snap(value: Float) {
        this.value = value
        target = value
        velocity = 0f
    }

    fun finish() = snap(target)

    fun step(seconds: Float) {
        if (atRest) return
        val omega = (2 * PI / response).toFloat()
        val damping = 2 * (1 - bounce) * omega
        var left = min(seconds, 0.064f)
        while (left > 0f) {
            val dt = min(left, 1 / 240f)
            velocity += (-omega * omega * (value - target) - damping * velocity) * dt
            value += velocity * dt
            left -= dt
        }
        if (abs(value - target) < epsilon && abs(velocity) < epsilon * 20) finish()
    }
}

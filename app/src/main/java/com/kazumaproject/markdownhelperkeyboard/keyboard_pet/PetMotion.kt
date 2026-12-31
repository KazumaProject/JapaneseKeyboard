package com.kazumaproject.markdownhelperkeyboard.keyboard_pet

import kotlin.math.sin

/** Track two contacts relative to the keys. The chameleon follows just the newest held one. */
internal class PetMotion {
    class Paw(val homeX: Float, val homeY: Float) {
        var x = 0f
        var y = 0f
        var start = PAST
        var deleting = false
        var pointerId = NO_POINTER
        var released = PAST
        val held get() = pointerId != NO_POINTER

        fun release(now: Long) {
            if (!held) return
            pointerId = NO_POINTER
            released = now
        }

        fun extend(now: Long, dog: Boolean): Float {
            val age = now - start
            val lead = if (dog) 8 else 22
            val travel = if (dog) 106 else 77
            val t = ((age - lead) / travel.toFloat()).coerceIn(0f, 1f)
            val amount = 1 - (1 - t) * (1 - t)
            // Let a quick tap land, but never start returning during a long press.
            if (held) return amount
            return amount * (1 - smooth((now - maxOf(start + 174L, released)) / 174f))
        }
    }

    val left = Paw(-10.5f, 2.75f)
    val right = Paw(8.2f, 3.05f)
    val pose = PetPose()
    private var lastPaw = left
    private var firstContact = PAST
    private var hit = PAST
    private var stroked = PAST
    private var streak = 0
    private var lookX = 0f
    private var lookY = 0f
    private var previousFrame = PAST
    private var raised = 0f
    private var braced = 0f

    fun reach(now: Long, x: Float, y: Float, anchorX: Float, deleting: Boolean, pointerId: Int = NO_POINTER) {
        if (left.held && right.held) return
        if (!left.held && !right.held) firstContact = now
        val gap = now - hit
        streak = if (gap < 225) streak + 1 else 1
        lastPaw = when {
            left.held -> right
            right.held -> left
            gap < 268 -> if (lastPaw === left) right else left
            x > anchorX -> right
            else -> left
        }
        lastPaw.pointerId = pointerId
        lastPaw.released = now
        lastPaw.x = x
        lastPaw.y = y
        lastPaw.start = now
        lastPaw.deleting = deleting
        hit = now
        stroked = PAST
    }

    fun move(pointerId: Int, x: Float, y: Float) {
        val paw = when (pointerId) {
            left.pointerId -> left
            right.pointerId -> right
            else -> return
        }
        paw.x = x
        paw.y = y
    }

    fun release(now: Long, pointerId: Int = NO_POINTER) {
        if (pointerId == NO_POINTER || left.pointerId == pointerId) left.release(now)
        if (pointerId == NO_POINTER || right.pointerId == pointerId) right.release(now)
        if (left.held && !right.held) lastPaw = left
        if (right.held && !left.held) lastPaw = right
    }

    fun needsReachLayer(width: Int, height: Int, originX: Float, top: Int, scale: Float): Boolean {
        fun outside(x: Float, y: Float): Boolean {
            val px = originX + x * scale
            val py = top + y * scale
            // Start in the strip above the keys, before the tip crosses the window edge.
            return px < 0f || px >= width || y < 0f || py >= height
        }
        return with(pose) {
            (leftAmount > 0f && outside(leftX, leftY)) ||
                (rightAmount > 0f && outside(rightX, rightY)) ||
                (tongueAmount > 0f && outside(tongueX, tongueY))
        }
    }

    fun pat(now: Long) {
        if (now - stroked < 235) return
        stroked = now
        hit = PAST
        streak = 0
    }

    fun patAge(now: Long) = now - stroked

    // Retarget a single extension when the fingers overlap, without retracting between them.
    private fun tongueExtension(now: Long, contactAge: Long): Float {
        val age = now - firstContact
        val t = ((age - 34) / 88f).coerceIn(0f, 1f)
        val amount = 1 - (1 - t) * (1 - t)
        return amount * (1 - smooth(minOf(age - 203L, contactAge) / 204f))
    }

    /** Return the delay to the next drawing. A sleeping pet doesn't run a frame loop. */
    fun update(now: Long, kind: PetKind, anchorX: Float, scale: Float): Long {
        val dog = kind == PetKind.DOG
        val chameleon = kind == PetKind.CHAMELEON
        val dt = (now - previousFrame).coerceIn(0, 90)
        previousFrame = now
        val age = now - hit
        val patAge = patAge(now)
        val idle = now % 4800
        val contactAge = if (left.held || right.held) 0L else now - maxOf(left.released, right.released)
        val resting = contactAge > 1000 && patAge > 1250
        val glance = if (resting) pulse(idle, 270, 499, 970, 1400) else 0f
        val follow = 1f - smooth((contactAge - if (dog) 375 else 640) / if (dog) 460f else 230f)
        val lean = pulse(age, 30, 138, 240, 490)
        val pop = if (dog) pulse(age, 0, 48, 63, 125) else 0f
        val pat = pulse(patAge, 0, 115, 741, 1110)
        val rush = if (streak >= 4) 1 - smooth((age - 235) / 360f) else 0f
        val impact = pulse(age, if (dog) 63 else 30, 128, 181, 352)
        val dx = (lastPaw.x - anchorX) / scale
        val dy = lastPaw.y / scale
        val tracking = (dt / 33f).coerceAtMost(1f)
        lookX += ((dx / 65).coerceIn(-1f, 1f) - lookX) * tracking
        lookY += ((dy / 65).coerceIn(.25f, 1f) - lookY) * tracking
        // A second hit before landing keeps the dog up and the cat leaning.
        raised = maxOf(pulse(age, 0, 83, 402, 859), pat * .84f, raised - dt / 210f)
        braced = maxOf(lean, braced - dt / 170f)

        with(pose) {
            time = now
            deleting = age < 390 && lastPaw.deleting
            blink = if (deleting || patAge < 1000) 1f else pulse(idle, 1425, 1505, 1540, 1625)
            gx = lookX
            gy = lookY
            this.rush = rush
            twitch = glance * .18f * sin(idle * .021f) + impact * (if (dog) -.2f else .13f) + pat * .22f
            nod = impact - .88f * pop
            cuddle = pat
            tilt = (if (dog) 1f else .74f) * (glance + .69f * pat * sin(patAge * .006f))
            sniff = if (dog) glance * sin(idle * .023f) else 0f
            this.glance = glance
            this.follow = follow
            lick = if (dog) pulse(patAge, 245, 365, 445, 615) else 0f
            rise = if (dog) raised else 0f
            this.lean = braced
            kick = pulse(age, 44, 126, 170, 354) - .72f * pulse(age, 183, 273, 300, 510)
            tongueX = dx
            tongueY = dy
            tongueAmount = if (chameleon) tongueExtension(now, contactAge) else 0f
            leftAmount = if (chameleon) 0f else left.extend(now, dog)
            rightAmount = if (chameleon) 0f else right.extend(now, dog)
            leftX = mix(if (dog) -13f else left.homeX, (left.x - anchorX) / scale, leftAmount)
            rightX = mix(if (dog) 13f else right.homeX, (right.x - anchorX) / scale, rightAmount)
            leftY = mix(if (dog) 1.3f else left.homeY, left.y / scale, leftAmount)
            rightY = mix(if (dog) 1.3f else right.homeY, right.y / scale, rightAmount)
            leftPhase = ((now - left.start) / 165f).coerceAtMost(2f)
            rightPhase = ((now - right.start) / 165f).coerceAtMost(2f)
        }
        return when {
            age < 390 || (!left.held && !right.held && contactAge < 200) || patAge < 650 -> 16L
            !resting || idle < 1660 -> 34L
            else -> 4800L - idle
        }
    }

    private companion object {
        const val NO_POINTER = -1
        const val PAST = -10_000L
        fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
        fun smooth(value: Float): Float {
            val t = value.coerceIn(0f, 1f)
            return t * t * (3 - 2 * t)
        }
        fun pulse(t: Long, start: Int, peak: Int, end: Int, stop: Int) =
            smooth((t - start).toFloat() / (peak - start)) * (1 - smooth((t - end).toFloat() / (stop - end)))
    }
}

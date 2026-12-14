package com.qingke.desk.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeIndexMotionTest {

    @Test
    fun gaussianWavePeaksAtFingerAndDecaysSymmetrically() {
        val peak = computeAlphabetWaveFactor(itemCenterY = 200f, fingerY = 200f, waveRadiusPx = 80f)
        val up = computeAlphabetWaveFactor(itemCenterY = 120f, fingerY = 200f, waveRadiusPx = 80f)
        val down = computeAlphabetWaveFactor(itemCenterY = 280f, fingerY = 200f, waveRadiusPx = 80f)
        val far = computeAlphabetWaveFactor(itemCenterY = 440f, fingerY = 200f, waveRadiusPx = 80f)

        assertEquals(1f, peak, 1e-4f)
        assertEquals(up, down, 1e-4f)
        assertTrue(up < peak && far < up)
    }

    @Test
    fun waveDisplacementRespectsLeftAndRightDirections() {
        val rightSide = computeAlphabetWaveDisplacementPx(
            itemCenterY = 200f,
            fingerY = 200f,
            waveRadiusPx = 80f,
            basePullPx = 30f,
            inwardDistancePx = 20f,
            waveProgress = 1f,
            directionSign = -1f,
        )
        val leftSide = computeAlphabetWaveDisplacementPx(
            itemCenterY = 200f,
            fingerY = 200f,
            waveRadiusPx = 80f,
            basePullPx = 30f,
            inwardDistancePx = 20f,
            waveProgress = 1f,
            directionSign = 1f,
        )
        assertTrue(rightSide < 0f)
        assertTrue(leftSide > 0f)
        assertEquals(-rightSide, leftSide, 1e-4f)
    }

    @Test
    fun edgeTriggerYieldsToSystemBackOnHorizontalInwardSwipe() {
        val decisionRight = evaluateEdgeTriggerGesture(
            deltaX = -32f,
            deltaY = 4f,
            isRightSide = true,
            elapsedMs = 45L,
            verticalThresholdPx = 72f,
            yieldHorizontalThresholdPx = 28f,
            holdMaxMovePx = 42f,
        )
        val decisionLeft = evaluateEdgeTriggerGesture(
            deltaX = 32f,
            deltaY = 4f,
            isRightSide = false,
            elapsedMs = 45L,
            verticalThresholdPx = 72f,
            yieldHorizontalThresholdPx = 28f,
            holdMaxMovePx = 42f,
        )
        assertEquals(EdgeGestureDecision.YIELD_TO_SYSTEM, decisionRight)
        assertEquals(EdgeGestureDecision.YIELD_TO_SYSTEM, decisionLeft)
    }

    @Test
    fun edgeTriggerIgnoresSmallJitterAndActivatesOnVerticalOrHold() {
        val jitter = evaluateEdgeTriggerGesture(
            deltaX = -6f,
            deltaY = 18f,
            isRightSide = true,
            elapsedMs = 60L,
            verticalThresholdPx = 72f,
            yieldHorizontalThresholdPx = 28f,
            holdMaxMovePx = 42f,
        )
        assertEquals(EdgeGestureDecision.UNDECIDED, jitter)

        val vertical = evaluateEdgeTriggerGesture(
            deltaX = -8f,
            deltaY = 80f,
            isRightSide = true,
            elapsedMs = 80L,
            verticalThresholdPx = 72f,
            yieldHorizontalThresholdPx = 28f,
            holdMaxMovePx = 42f,
        )
        assertEquals(EdgeGestureDecision.ACTIVATE, vertical)

        val hold = evaluateEdgeTriggerGesture(
            deltaX = -4f,
            deltaY = 6f,
            isRightSide = true,
            elapsedMs = 190L,
            verticalThresholdPx = 72f,
            yieldHorizontalThresholdPx = 28f,
            holdMaxMovePx = 42f,
        )
        assertEquals(EdgeGestureDecision.ACTIVATE, hold)
    }

    @Test
    fun alphabetWaveHandlesZeroRadiusAndZeroProgressSafely() {
        val factor = computeAlphabetWaveFactor(itemCenterY = 200f, fingerY = 250f, waveRadiusPx = 0f)
        assertTrue(factor.isFinite())
        assertTrue(factor in 0f..1f)

        val zeroDisp = computeAlphabetWaveDisplacementPx(
            itemCenterY = 200f,
            fingerY = 200f,
            waveRadiusPx = 80f,
            basePullPx = 30f,
            inwardDistancePx = 20f,
            waveProgress = 0f,
            directionSign = -1f,
        )
        assertEquals(0f, zeroDisp, 1e-5f)
    }
}

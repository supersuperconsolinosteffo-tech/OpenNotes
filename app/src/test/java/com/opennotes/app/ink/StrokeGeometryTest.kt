package com.opennotes.app.ink

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StrokeGeometryTest {
    @Test
    fun lassoIncludesInteriorAndBoundaryPoints() {
        val polygon = listOf(
            PagePoint(0f, 0f), PagePoint(20f, 0f),
            PagePoint(20f, 20f), PagePoint(0f, 20f),
        )
        assertTrue(StrokeGeometry.containsPoint(polygon, PagePoint(10f, 10f)))
        assertTrue(StrokeGeometry.containsPoint(polygon, PagePoint(0f, 9f)))
        assertFalse(StrokeGeometry.containsPoint(polygon, PagePoint(25f, 10f)))
    }

    @Test
    fun lassoSelectsSegmentsThatCrossThePolygon() {
        val polygon = listOf(
            PagePoint(10f, 10f), PagePoint(30f, 10f),
            PagePoint(30f, 30f), PagePoint(10f, 30f),
        )
        assertTrue(StrokeGeometry.strokeTouchesLasso(listOf(PagePoint(0f, 20f), PagePoint(40f, 20f)), polygon))
        assertFalse(StrokeGeometry.strokeTouchesLasso(listOf(PagePoint(0f, 5f), PagePoint(40f, 5f)), polygon))
    }

    @Test
    fun eraserChecksDistanceBetweenSegmentsNotOnlySamplePoints() {
        val ink = listOf(PagePoint(0f, 0f), PagePoint(100f, 0f))
        val eraser = listOf(PagePoint(50f, 8f), PagePoint(50f, 12f))
        assertTrue(StrokeGeometry.polylineHitsPolyline(ink, eraser, radius = 9f))
        assertFalse(StrokeGeometry.polylineHitsPolyline(ink, eraser, radius = 7f))
    }
}

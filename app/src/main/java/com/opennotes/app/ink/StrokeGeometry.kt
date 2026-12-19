package com.opennotes.app.ink

data class PagePoint(val x: Float, val y: Float)

object StrokeGeometry {
    fun containsPoint(polygon: List<PagePoint>, point: PagePoint): Boolean {
        if (polygon.size < 3) return false
        var inside = false
        var previous = polygon.last()
        for (current in polygon) {
            if (distanceToSegmentSquared(point, previous, current) < 0.0001f) return true
            val crosses = (current.y > point.y) != (previous.y > point.y) &&
                point.x < (previous.x - current.x) * (point.y - current.y) /
                (previous.y - current.y) + current.x
            if (crosses) inside = !inside
            previous = current
        }
        return inside
    }

    fun polylineHitsPolyline(
        first: List<PagePoint>,
        second: List<PagePoint>,
        radius: Float,
    ): Boolean {
        if (first.isEmpty() || second.isEmpty()) return false
        val limit = radius.coerceAtLeast(0f) * radius.coerceAtLeast(0f)
        if (first.size == 1 && second.size == 1) {
            return distanceSquared(first[0], second[0]) <= limit
        }
        if (first.size == 1) return second.zipWithNext().any {
            distanceToSegmentSquared(first[0], it.first, it.second) <= limit
        }
        if (second.size == 1) return first.zipWithNext().any {
            distanceToSegmentSquared(second[0], it.first, it.second) <= limit
        }
        for (a in first.zipWithNext()) {
            for (b in second.zipWithNext()) {
                if (segmentsIntersect(a.first, a.second, b.first, b.second) ||
                    segmentDistanceSquared(a.first, a.second, b.first, b.second) <= limit
                ) return true
            }
        }
        return false
    }

    fun strokeTouchesLasso(stroke: List<PagePoint>, polygon: List<PagePoint>): Boolean {
        if (stroke.isEmpty() || polygon.size < 3) return false
        if (stroke.any { containsPoint(polygon, it) }) return true
        val polygonEdges = polygon + polygon.first()
        return stroke.zipWithNext().any { segment ->
            polygonEdges.zipWithNext().any { edge ->
                segmentsIntersect(segment.first, segment.second, edge.first, edge.second)
            }
        }
    }

    private fun segmentDistanceSquared(a: PagePoint, b: PagePoint, c: PagePoint, d: PagePoint): Float {
        return minOf(
            distanceToSegmentSquared(a, c, d),
            distanceToSegmentSquared(b, c, d),
            distanceToSegmentSquared(c, a, b),
            distanceToSegmentSquared(d, a, b),
        )
    }

    private fun distanceToSegmentSquared(point: PagePoint, start: PagePoint, end: PagePoint): Float {
        val dx = end.x - start.x
        val dy = end.y - start.y
        val lengthSquared = dx * dx + dy * dy
        if (lengthSquared == 0f) return distanceSquared(point, start)
        val projection = (((point.x - start.x) * dx + (point.y - start.y) * dy) / lengthSquared)
            .coerceIn(0f, 1f)
        return distanceSquared(point, PagePoint(start.x + projection * dx, start.y + projection * dy))
    }

    private fun distanceSquared(a: PagePoint, b: PagePoint): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return dx * dx + dy * dy
    }

    private fun segmentsIntersect(a: PagePoint, b: PagePoint, c: PagePoint, d: PagePoint): Boolean {
        val abC = cross(a, b, c)
        val abD = cross(a, b, d)
        val cdA = cross(c, d, a)
        val cdB = cross(c, d, b)
        if (((abC > 0f && abD < 0f) || (abC < 0f && abD > 0f)) &&
            ((cdA > 0f && cdB < 0f) || (cdA < 0f && cdB > 0f))
        ) return true
        return (abC == 0f && distanceToSegmentSquared(c, a, b) < 0.0001f) ||
            (abD == 0f && distanceToSegmentSquared(d, a, b) < 0.0001f) ||
            (cdA == 0f && distanceToSegmentSquared(a, c, d) < 0.0001f) ||
            (cdB == 0f && distanceToSegmentSquared(b, c, d) < 0.0001f)
    }

    private fun cross(a: PagePoint, b: PagePoint, c: PagePoint): Float =
        (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)
}

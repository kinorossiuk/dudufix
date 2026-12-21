package com.dudufix.cockpit.domain.weather

import java.io.InputStream

// Shared with the browser preview. Each tab-separated row is one polygon's
// label, bounds and open ring in longitude/latitude order (WGS84 × 10,000).
internal fun weatherRegion(latitude: Double, longitude: Double, input: InputStream): String? {
    val x = longitude * 10_000
    val y = latitude * 10_000
    return input.bufferedReader().useLines { rows ->
        rows.firstNotNullOfOrNull { row ->
            val fields = row.split('\t', limit = 6)
            if (fields.size != 6 ||
                x !in fields[1].toDouble()..fields[3].toDouble() ||
                y !in fields[2].toDouble()..fields[4].toDouble()
            ) return@firstNotNullOfOrNull null

            // Only decode the few rings whose bounding boxes contain this fix.
            val points = fields[5].split(',').map(String::toDouble)
            var inside = false
            var previous = points.size - 2
            for (index in points.indices step 2) {
                val x1 = points[previous]
                val y1 = points[previous + 1]
                val x2 = points[index]
                val y2 = points[index + 1]
                if ((y1 > y) != (y2 > y) && x < x1 + (y - y1) * (x2 - x1) / (y2 - y1)) {
                    inside = !inside
                }
                previous = index
            }
            fields[0].takeIf { inside }
        }
    }
}

package com.meshlink.app.domain.map

import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class MapBoundingBox(
    val minLat: Double,
    val minLon: Double,
    val maxLat: Double,
    val maxLon: Double
) {
    val centerLat: Double get() = (minLat + maxLat) / 2.0
    val centerLon: Double get() = (minLon + maxLon) / 2.0
}

/**
 * Shared grid-cell snapping, bounding-box, and edge-proximity math matching backend map_region_service.py.
 * Ensures exact coordinates never leave the device in map region requests.
 */
object MapGridSnapper {

    const val GRID_STEP_DEG = 0.08
    const val CELL_MARGIN_KM = 1.5
    const val MIN_RADIUS_KM = 5
    const val MAX_RADIUS_KM = 30
    const val DEFAULT_RADIUS_KM = 20
    const val DEFAULT_EDGE_TRIGGER_KM = 5

    private val CELL_REGEX = Regex("^cell_(-?\\d{1,5})_(-?\\d{1,5})$")

    fun clampLat(lat: Double): Double = lat.coerceIn(-85.0, 85.0)
    fun clampLon(lon: Double): Double = lon.coerceIn(-180.0, 179.999999)
    fun clampRadiusKm(radiusKm: Int): Int = radiusKm.coerceIn(MIN_RADIUS_KM, MAX_RADIUS_KM)

    fun snapToCell(lat: Double, lon: Double): String {
        val cLat = clampLat(lat)
        val cLon = clampLon(lon)
        val latIdx = floor(cLat / GRID_STEP_DEG).toInt()
        val lonIdx = floor(cLon / GRID_STEP_DEG).toInt()
        return "cell_${latIdx}_$lonIdx"
    }

    fun parseCellId(cell: String): Pair<Int, Int> {
        val m = CELL_REGEX.matchEntire(cell.trim())
            ?: throw IllegalArgumentException("Malformed grid cell '$cell'")
        val latIdx = m.groupValues[1].toInt()
        val lonIdx = m.groupValues[2].toInt()
        require(latIdx * GRID_STEP_DEG >= -85.0 && (latIdx + 1) * GRID_STEP_DEG <= 85.08) {
            "Cell latitude index out of bounds"
        }
        require(lonIdx * GRID_STEP_DEG >= -180.0 && (lonIdx + 1) * GRID_STEP_DEG <= 180.08) {
            "Cell longitude index out of bounds"
        }
        return latIdx to lonIdx
    }

    fun buildRegionId(cell: String, radiusKm: Int): String {
        val (latIdx, lonIdx) = parseCellId(cell)
        val r = clampRadiusKm(radiusKm)
        return "cell_${latIdx}_${lonIdx}_r$r"
    }

    fun computeCellBbox(latIdx: Int, lonIdx: Int, radiusKm: Int): MapBoundingBox {
        val r = clampRadiusKm(radiusKm)
        val cellMinLat = latIdx * GRID_STEP_DEG
        val cellMaxLat = (latIdx + 1) * GRID_STEP_DEG
        val cellMinLon = lonIdx * GRID_STEP_DEG
        val cellMaxLon = (lonIdx + 1) * GRID_STEP_DEG

        val centerLat = (cellMinLat + cellMaxLat) / 2.0
        val expandKm = r + CELL_MARGIN_KM
        val dlat = expandKm / 110.574
        val cosLat = max(0.2, cos(Math.toRadians(centerLat)))
        val dlon = expandKm / (111.320 * cosLat)

        return MapBoundingBox(
            minLat = round6(max(-85.0, cellMinLat - dlat)),
            minLon = round6(max(-180.0, cellMinLon - dlon)),
            maxLat = round6(min(85.0, cellMaxLat + dlat)),
            maxLon = round6(min(180.0, cellMaxLon + dlon))
        )
    }

    fun isInsideBbox(lat: Double, lon: Double, bbox: MapBoundingBox): Boolean =
        lat in bbox.minLat..bbox.maxLat && lon in bbox.minLon..bbox.maxLon

    /**
     * Distance in km from (lat, lon) to the nearest edge of [bbox].
     * Positive when strictly inside, <= 0 when on boundary or outside.
     */
    fun distanceToEdgeKm(lat: Double, lon: Double, bbox: MapBoundingBox): Double {
        if (!isInsideBbox(lat, lon, bbox)) return -1.0
        val cosLat = max(0.2, cos(Math.toRadians(lat)))
        val southKm = (lat - bbox.minLat) * 110.574
        val northKm = (bbox.maxLat - lat) * 110.574
        val westKm = (lon - bbox.minLon) * 111.320 * cosLat
        val eastKm = (bbox.maxLon - lon) * 111.320 * cosLat
        return min(min(southKm, northKm), min(westKm, eastKm))
    }

    /**
     * Evaluates auto-download trigger rules:
     * - No READY regions covering current position, OR
     * - User is within [edgeThresholdKm] of all READY regions' edges, OR
     * - [latestVersion] differs from existing region's version (monthly refresh).
     */
    fun shouldAutoDownloadForLocation(
        lat: Double,
        lon: Double,
        // (regionId, bbox, dataVersion)
        readyRegions: List<Triple<String, MapBoundingBox, String>>,
        edgeThresholdKm: Int = DEFAULT_EDGE_TRIGGER_KM,
        latestVersion: String? = null
    ): Boolean {
        if (readyRegions.isEmpty()) return true
        val covering = readyRegions.filter { (_, bbox, _) ->
            distanceToEdgeKm(lat, lon, bbox) > edgeThresholdKm.toDouble()
        }
        if (covering.isEmpty()) return true
        if (!latestVersion.isNullOrBlank()) {
            return covering.none { (_, _, ver) -> ver == latestVersion }
        }
        return false
    }

    /**
     * Estimates compressed Mapsforge .map size in MB for UX display prior to Wi-Fi/mobile download.
     */
    fun estimatedSizeMb(radiusKm: Int): Int {
        val r = clampRadiusKm(radiusKm)
        return when {
            r <= 8 -> 12
            r <= 15 -> 22
            r <= 22 -> 34
            else -> 52
        }
    }

    /**
     * Automatic India regional zone fallback selection when the cell generator backend is unreachable.
     */
    fun pickFallbackIndiaZoneId(lat: Double, lon: Double): String {
        val cLat = clampLat(lat)
        val cLon = clampLon(lon)
        return when {
            cLat >= 25.5 -> if (cLon >= 89.5) "north-eastern-zone" else "northern-zone"
            cLon >= 84.5 -> "eastern-zone"
            cLat <= 16.5 -> "southern-zone"
            cLon <= 75.5 -> "western-zone"
            else -> "central-zone"
        }
    }

    private fun round6(v: Double): Double = kotlin.math.round(v * 1_000_000.0) / 1_000_000.0
}

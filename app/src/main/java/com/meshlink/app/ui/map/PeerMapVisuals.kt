package com.meshlink.app.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import org.osmdroid.util.GeoPoint
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

internal const val SELF_LOCATION_COLOR: Int = 0xFF0284C7.toInt() // #0284C7 primary blue reserved for Me

internal val PEER_HUMAN_PALETTE: List<Int> = listOf(
    0xFF10B981.toInt(), // Emerald #10B981
    0xFFF59E0B.toInt(), // Amber #F59E0B
    0xFFF43F5E.toInt(), // Rose #F43F5E
    0xFF8B5CF6.toInt(), // Violet #8B5CF6
    0xFF06B6D4.toInt(), // Cyan #06B6D4
    0xFFEC4899.toInt(), // Pink #EC4899
    0xFF84CC16.toInt(), // Lime #84CC16
    0xFFEA580C.toInt(), // Deep Orange #EA580C
    0xFF6366F1.toInt(), // Indigo #6366F1
    0xFF0D9488.toInt()  // Deep Teal #0D9488
)

internal fun isValidCoordinate(lat: Double?, lon: Double?): Boolean {
    if (lat == null || lon == null) return false
    if (lat.isNaN() || lat.isInfinite() || lon.isNaN() || lon.isInfinite()) return false
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return false
    return !(lat == 0.0 && lon == 0.0)
}

/**
 * Assigns a deterministic, collision-free color from [PEER_HUMAN_PALETTE] to each peer ID
 * for up to palette size peers (with round-robin cycling beyond that).
 */
internal fun assignPeerColors(peerIds: Collection<String>): Map<String, Int> {
    if (peerIds.isEmpty()) return emptyMap()
    val sortedIds = peerIds.distinct().sorted()
    val usedSlots = HashSet<Int>(sortedIds.size)
    val assignments = LinkedHashMap<String, Int>(sortedIds.size)
    val paletteSize = PEER_HUMAN_PALETTE.size

    for (id in sortedIds) {
        val preferred = ((id.hashCode().toLong() and 0x7FFFFFFFL) % paletteSize).toInt()
        var chosen = preferred
        if (usedSlots.size < paletteSize) {
            while (usedSlots.contains(chosen)) {
                chosen = (chosen + 1) % paletteSize
            }
            usedSlots.add(chosen)
        }
        assignments[id] = PEER_HUMAN_PALETTE[chosen]
    }
    return assignments
}

/**
 * Computes map display positions for every valid peer. When two peers share identical or
 * near-identical coordinates (e.g., phones indoors on the same table or overlapping "Me"),
 * separates them on a small deterministic ring (~18 m) so every human icon stays visible and tappable.
 */
internal fun computeNonOverlappingPoints(
    nodes: List<MeshNode>,
    myLat: Double? = null,
    myLon: Double? = null
): Map<String, GeoPoint> {
    val placed = mutableListOf<Pair<Double, Double>>()
    if (isValidCoordinate(myLat, myLon)) {
        placed.add(myLat!! to myLon!!)
    }

    val result = LinkedHashMap<String, GeoPoint>(nodes.size)
    val sortedNodes = nodes
        .filter { isValidCoordinate(it.latitude, it.longitude) }
        .sortedBy { it.id }

    val thresholdDeg = 0.00008 // ~9 meters
    val baseRadiusDeg = 0.00018 // ~20 meters

    for (node in sortedNodes) {
        val rawLat = node.latitude!!
        val rawLon = node.longitude!!
        val cosLat = max(0.25, cos(Math.toRadians(rawLat)))

        var candidateLat = rawLat
        var candidateLon = rawLon
        var attempt = 0

        while (placed.any { (pLat, pLon) ->
                abs(pLat - candidateLat) < thresholdDeg && abs(pLon - candidateLon) < thresholdDeg
            } && attempt < 24
        ) {
            val ring = 1 + (attempt / 6)
            val angle = ((attempt % 6) * (2.0 * Math.PI / 6.0)) + ((ring - 1) * 0.45)
            val radius = baseRadiusDeg * ring
            candidateLat = (rawLat + radius * sin(angle)).coerceIn(-89.999, 89.999)
            candidateLon = (rawLon + (radius / cosLat) * cos(angle)).coerceIn(-179.999, 179.999)
            attempt++
        }

        placed.add(candidateLat to candidateLon)
        result[node.id] = GeoPoint(candidateLat, candidateLon)
    }

    return result
}

internal const val HUMAN_PIN_ANCHOR_V = 0.38f

/**
 * Draws a high-contrast colored circular badge containing a crisp white human/person silhouette,
 * optional multi-hop indicator badge, and a compact name pill directly below.
 */
internal fun createHumanPinBitmap(
    colorInt: Int,
    label: String,
    isDirect: Boolean,
    hopCount: Int,
    density: Float
): Bitmap {
    val scale = density.coerceIn(1.5f, 4.0f)
    val circleRadius = 15f * scale
    val shortLabel = label.trim().ifEmpty { "Peer" }.take(11)

    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        textSize = 10.5f * scale
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    val textWidth = textPaint.measureText(shortLabel)
    val pillWidth = max(36f * scale, textWidth + 12f * scale)
    val pillHeight = 16f * scale
    val shadowPad = 3f * scale

    val width = max((circleRadius * 2f) + shadowPad * 2f + 10f * scale, pillWidth + shadowPad * 2f).toInt()
    val circleCenterY = shadowPad + circleRadius + 4f * scale
    val pillTop = circleCenterY + circleRadius + 3f * scale
    val height = (pillTop + pillHeight + shadowPad).toInt()

    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val centerX = width / 2f

    // Subtle dark outer halo for separation on light & dark map tiles
    val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(145, 15, 23, 42)
        style = Paint.Style.FILL
    }
    canvas.drawCircle(centerX, circleCenterY + 1.5f * scale, circleRadius + 2.5f * scale, haloPaint)

    // Crisp white outer border
    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        style = Paint.Style.FILL
    }
    canvas.drawCircle(centerX, circleCenterY, circleRadius + 2f * scale, borderPaint)

    // Peer-specific distinct fill color
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorInt
        style = Paint.Style.FILL
    }
    canvas.drawCircle(centerX, circleCenterY, circleRadius, fillPaint)

    // Centered white human/person silhouette (head + shoulders)
    drawHumanSilhouette(canvas, centerX, circleCenterY, circleRadius * 0.72f, AndroidColor.WHITE)

    // Compact hop badge when peer is multi-hop (>1)
    if (!isDirect && hopCount > 1) {
        val badgeRadius = 6.5f * scale
        val badgeCx = centerX + circleRadius * 0.75f
        val badgeCy = circleCenterY - circleRadius * 0.72f
        val badgeBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.WHITE
            style = Paint.Style.FILL
        }
        val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.rgb(30, 41, 59)
            style = Paint.Style.FILL
        }
        val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.WHITE
            textSize = 7.5f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawCircle(badgeCx, badgeCy, badgeRadius + 1f * scale, badgeBorder)
        canvas.drawCircle(badgeCx, badgeCy, badgeRadius, badgeFill)
        val fm = badgeText.fontMetrics
        val badgeTextY = badgeCy - (fm.ascent + fm.descent) / 2f
        canvas.drawText("${hopCount}h", badgeCx, badgeTextY, badgeText)
    }

    // Readable dark pill with peer name below the human icon
    val pillLeft = centerX - pillWidth / 2f
    val pillRect = RectF(pillLeft, pillTop, pillLeft + pillWidth, pillTop + pillHeight)
    val pillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(232, 15, 23, 42)
        style = Paint.Style.FILL
    }
    val pillStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorInt
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * scale
    }
    canvas.drawRoundRect(pillRect, pillHeight / 2f, pillHeight / 2f, pillBg)
    canvas.drawRoundRect(pillRect, pillHeight / 2f, pillHeight / 2f, pillStroke)

    val textFm = textPaint.fontMetrics
    val textY = pillRect.centerY() - (textFm.ascent + textFm.descent) / 2f
    canvas.drawText(shortLabel, centerX, textY, textPaint)

    return bitmap
}

/**
 * Draws the local user's human icon in primary Nexus Blue (#0284C7) so "Me" stays visually
 * distinct from every peer's assigned color.
 */
internal fun createMyLocationHumanBitmap(density: Float): Bitmap {
    val scale = density.coerceIn(1.5f, 4.0f)
    val radius = 14f * scale
    val size = ((radius + 4f * scale) * 2f).toInt()
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val cx = size / 2f
    val cy = size / 2f

    val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(120, 2, 132, 199)
        style = Paint.Style.FILL
    }
    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        style = Paint.Style.FILL
    }
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = SELF_LOCATION_COLOR
        style = Paint.Style.FILL
    }

    canvas.drawCircle(cx, cy, radius + 3.5f * scale, haloPaint)
    canvas.drawCircle(cx, cy, radius + 1.8f * scale, borderPaint)
    canvas.drawCircle(cx, cy, radius, fillPaint)
    drawHumanSilhouette(canvas, cx, cy, radius * 0.72f, AndroidColor.WHITE)
    return bitmap
}

private fun drawHumanSilhouette(
    canvas: Canvas,
    cx: Float,
    cy: Float,
    glyphRadius: Float,
    colorInt: Int
) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorInt
        style = Paint.Style.FILL
    }
    val headRadius = glyphRadius * 0.30f
    val headCy = cy - glyphRadius * 0.32f
    canvas.drawCircle(cx, headCy, headRadius, paint)

    val shouldersRect = RectF(
        cx - glyphRadius * 0.62f,
        cy + glyphRadius * 0.04f,
        cx + glyphRadius * 0.62f,
        cy + glyphRadius * 0.96f
    )
    canvas.drawArc(shouldersRect, 180f, 180f, true, paint)
}

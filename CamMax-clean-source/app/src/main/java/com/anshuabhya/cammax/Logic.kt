package com.anshuabhya.cammax

data class Speed(val width: Int, val height: Int, val min: Int, val max: Int)

fun List<Speed>.supportsFixed(w: Int, h: Int, fps: Int) =
    any { it.width == w && it.height == h && it.min == fps && it.max == fps }

fun zoomStops(min: Float, max: Float) = listOf(min, 1f, 2f, 3f, 5f, 10f, max)
    .filter { it in min..max }.distinct().sorted()

// Crop dimensions are relative to the upright output, including landscape-native tablets.
fun cropSize(width: Int, height: Int, display: Int, target: Int, ratio: Pair<Int,Int>?): Pair<Int,Int> {
    require(width > 0 && height > 0)
    val (long, short) = ratio ?: (maxOf(width,height) to minOf(width,height))
    val horizontal = (width > height) xor (display % 2 != target % 2)
    return if (horizontal) long to short else short to long
}

// OrientationEventListener reports clockwise device angles. Surface uses the inverse.
fun surfaceQuarter(degrees: Int, previous: Int): Int {
    if (degrees !in 0..359) return previous
    val nearest = ((degrees + 45) / 90) % 4
    val distance = (degrees + 360 - nearest * 90) % 360
    return if (distance in 36..324) previous else (4 - nearest) % 4
}

enum class Format(val suffix: String, val mime: String) {
    PHOTO("jpg", "image/jpeg"), VIDEO("mp4", "video/mp4"), RAW("dng","image/x-adobe-dng")
}

private val pattern = Regex("""CAMX_(\d+)\.(jpg|jpeg|mp4|dng)""", RegexOption.IGNORE_CASE)
fun mediaNumber(name: String) = pattern.matchEntire(name)?.groupValues?.get(1)?.toLongOrNull()
fun nextNumber(saved: Long, visible: Long) = Math.addExact(maxOf(saved, visible, 0L), 1L)
fun fileName(n: Long, format: Format) = "CAMX_" + n.toString().padStart(3, '0') + "." + format.suffix

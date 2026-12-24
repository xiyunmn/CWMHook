package com.xiyunmn.cwmhook.core.glass

data class GlassEffectsSpec(
    val blurRadiusDp: Float = 7f,
    val refractionScale: Float = 1f,
    val surfaceOpacity: Float = 0.5f,
    val highlightOpacity: Float = 0.75f,
    val shadowScale: Float = 1f,
    val dragStrength: Float = 1f,
    val capsuleScale: Float = 1f,
    val clickSpeed: Float = 0.6f,
    val tilt: Boolean = true,
    val press: Boolean = true,
) {
    val blur: Boolean get() = blurRadiusDp > 0f
    val refraction: Boolean get() = refractionScale > 0f
    val highlight: Boolean get() = highlightOpacity > 0f
    val shadow: Boolean get() = shadowScale > 0f
    val tracksLight: Boolean get() = highlight && tilt
    val refractionDp: Float get() = 32f * refractionScale

    companion object {
        /** 以完整 Tab 为基准。100% 留 2.75dp，最大档也保留 2dp 的玻璃边。 */
        fun capsuleInset(span: Float, density: Float, scale: Float): Float {
            val size = scale.coerceIn(0.75f, 1.25f)
            val normal = minOf(2.75f * density, span / 4f)
            return if (size <= 1f) {
                normal + (span / 2f - normal) * (1f - size)
            } else {
                normal - (normal - minOf(normal, 2f * density)) * (size - 1f) * 4f
            }
        }
    }
}

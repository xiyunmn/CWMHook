package com.xiyunmn.cwmhook.config.glassbar

import android.content.Context
import android.content.SharedPreferences

data class GlassBarsConfig(
    val mainEnabled: Boolean = false,
    val detailEnabled: Boolean = false,
    val catalogEnabled: Boolean = false,
    val enabled: Boolean = true,
    val main: GlassBarDimensions = GlassBarDimensions(),
    val detail: GlassBarDimensions = GlassBarDimensions(),
    val catalog: GlassBarDimensions = GlassBarDimensions(),
    val blurRadiusDp: Int = 7,
    val refractionPercent: Int = 100,
    val surfacePercent: Int = 50,
    val highlightPercent: Int = 100,
    val shadowPercent: Int = 100,
    val dragPercent: Int = 100,
    val capsulePercent: Int = 100,
    val speedPercent: Int = 100,
    val tilt: Boolean = true,
    val press: Boolean = true,
    val haptics: Boolean = true,
    val version: Int = 0,
) {
    val enabledCount: Int get() = listOf(mainEnabled, detailEnabled, catalogEnabled).count { it }
    val active: Boolean get() = enabled && enabledCount > 0

    fun toggleAll(): GlassBarsConfig = if (enabledCount == 0) {
        copy(enabled = true, mainEnabled = true, detailEnabled = true, catalogEnabled = true)
    } else copy(enabled = !enabled)
}

object GlassBarsConfigStore {
    private const val PREF = "cwmhook_glass_bars"

    fun defaultConfig() = GlassBarsConfig()

    fun readLocal(context: Context): GlassBarsConfig = read(preferences(context))

    internal fun read(prefs: SharedPreferences): GlassBarsConfig {
        fun dimensions(prefix: String) = GlassBarDimensions(
            prefs.getInt(prefix + "_height", GlassBarDimensions.DEFAULT_HEIGHT),
            prefs.getInt(prefix + "_width", GlassBarDimensions.DEFAULT_WIDTH),
            prefs.getInt(prefix + "_gap", GlassBarDimensions.DEFAULT_GAP),
        ).normalized()

        // 首次读取旧版开关时保留用户关闭的通道，写入新刻度后以刻度为准。
        fun strength(key: String, legacy: String, default: Int = 100, maximum: Int = 200): Int {
            val fallback = if (prefs.getBoolean(legacy, true)) default else 0
            return prefs.getInt(key, fallback).coerceIn(0, maximum)
        }
        return GlassBarsConfig(
            mainEnabled = prefs.getBoolean("main_enabled", false),
            detailEnabled = prefs.getBoolean("detail_enabled", false),
            catalogEnabled = prefs.getBoolean("catalog_enabled", false),
            enabled = prefs.getBoolean("enabled", true),
            main = dimensions("main"),
            detail = dimensions("detail"),
            catalog = dimensions("catalog"),
            blurRadiusDp = strength("blur_radius", "blur", 7, 14),
            refractionPercent = strength("refraction_percent", "refraction"),
            surfacePercent = prefs.getInt("surface_percent", 50).coerceIn(0, 100),
            highlightPercent = strength("highlight_percent", "highlight"),
            shadowPercent = strength("shadow_percent", "shadow"),
            dragPercent = prefs.getInt("drag_percent", 100).coerceIn(0, 200),
            capsulePercent = prefs.getInt("capsule_percent", 100).coerceIn(75, 125),
            speedPercent = prefs.getInt("speed_percent", 100).coerceIn(25, 175),
            tilt = prefs.getBoolean("tilt", true),
            press = prefs.getBoolean("press", true),
            haptics = prefs.getBoolean("haptics", true),
            version = prefs.getInt("version", 0).coerceAtLeast(0),
        )
    }

    private fun SharedPreferences.Editor.dimensions(prefix: String, value: GlassBarDimensions) = apply {
        val size = value.normalized()
        putInt(prefix + "_height", size.heightDp)
        putInt(prefix + "_width", size.widthPercent)
        putInt(prefix + "_gap", size.bottomGapDp)
    }

    fun writeLocal(context: Context, config: GlassBarsConfig): Boolean = preferences(context).edit()
        .putBoolean("main_enabled", config.mainEnabled)
        .putBoolean("detail_enabled", config.detailEnabled)
        .putBoolean("catalog_enabled", config.catalogEnabled)
        .putBoolean("enabled", config.enabled)
        .dimensions("main", config.main)
        .dimensions("detail", config.detail)
        .dimensions("catalog", config.catalog)
        .putInt("blur_radius", config.blurRadiusDp)
        .putInt("refraction_percent", config.refractionPercent)
        .putInt("surface_percent", config.surfacePercent)
        .putInt("highlight_percent", config.highlightPercent)
        .putInt("shadow_percent", config.shadowPercent)
        .putInt("drag_percent", config.dragPercent)
        .putInt("capsule_percent", config.capsulePercent)
        .putInt("speed_percent", config.speedPercent)
        .putBoolean("tilt", config.tilt)
        .putBoolean("press", config.press)
        .putBoolean("haptics", config.haptics)
        .putInt("version", config.version.coerceAtLeast(0))
        .commit()

    private fun preferences(context: Context): SharedPreferences =
        (context.applicationContext ?: context).getSharedPreferences(PREF, Context.MODE_PRIVATE)
}

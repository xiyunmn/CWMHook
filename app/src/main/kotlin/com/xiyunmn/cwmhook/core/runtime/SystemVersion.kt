package com.xiyunmn.cwmhook.core.runtime

import android.os.Build

/** 诊断页按需读取厂商版本。优先使用系统显示的完整构建号，避免用 Android 版本猜测厂商版本。 */
internal object SystemVersion {
    private val firmware = Regex("""(?:^|[_ ])(\d{1,2}\.\d+\.\d+\.\d+(?:\([A-Za-z0-9._-]+\))?(?:[_ -]?SP\d+)?)""")
    private val xiaomiBuild = Regex("""^(OS|V)(\d+(?:\.\d+){2,}(?:\.[A-Za-z0-9]+)*)$""")
    private val namedBuild = Regex(
        """(?i)\b(ColorOS|OxygenOS|HydrogenOS|realme UI|MagicOS|Magic UI|HarmonyOS|EMUI|Flyme(?: OS)?|OriginOS|Funtouch OS|ZUI|MyOS|RedMagic OS|Nothing OS|ZenUI|HiOS|XOS|HyperOS|MIUI|One UI)[_ -]*V?(\d[\w.()-]*)""",
    )

    fun read(): String {
        val getter = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
        }.getOrNull()
        val brand = Build.BRAND.takeUnless { it.isNullOrBlank() || it == Build.UNKNOWN } ?: Build.MANUFACTURER
        val skin = resolve(brand, Build.DISPLAY, Build.VERSION.INCREMENTAL) { key ->
            runCatching { getter?.invoke(null, key) as? String }.getOrNull()
        }
        val android = "Android ${Build.VERSION.RELEASE}"
        return if (skin == null) android else "$android · $skin"
    }

    private fun resolve(brand: String, display: String, incremental: String, read: (String) -> String?): String? {
        fun prop(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
            read(key)?.trim()?.takeIf {
                it.isNotBlank() && it != "0" && !it.equals("unknown", true) && !it.equals("null", true)
            }
        }

        prop("ro.lineage.version", "ro.lineage.build.version")?.let { return "LineageOS $it" }
        val hyper = prop("ro.mi.os.version.incremental")
        val miBuild = xiaomiBuild.matchEntire(incremental)
        if (hyper != null || miBuild?.groupValues?.get(1) == "OS") {
            return "HyperOS ${(hyper ?: incremental).removePrefix("OS")}"
        }
        prop("ro.mi.os.version.name")?.let { return "HyperOS ${it.removePrefix("OS")}" }
        if (miBuild != null &&
            (prop("ro.miui.ui.version.name") != null || brand.lowercase() in setOf("xiaomi", "redmi", "poco"))
        ) return "MIUI $incremental"
        prop("ro.miui.ui.version.name")?.let { return "MIUI $it" }

        prop("ro.build.version.oneui")?.let { value ->
            val code = value.toIntOrNull()
            if (code != null && code >= 10000) {
                val patch = if (code % 100 == 0) "" else ".${code % 100}"
                return "One UI ${code / 10000}.${code / 100 % 100}$patch"
            }
            if ('.' in value) return "One UI $value"
        }

        val build = prop("ro.build.display.id.show") ?: display
        val full = (firmware.find(build) ?: firmware.find(display))?.groupValues?.get(1)
        val realme = prop("ro.build.version.realmeui")
        val oxygen = prop("ro.oxygen.version")
        val oplus = prop("ro.build.version.oplusrom.display", "ro.build.version.oplusrom", "ro.build.version.opporom")
        val onePlus = brand.equals("oneplus", true)
        if (realme != null || oxygen != null || oplus != null ||
            (full != null && brand.lowercase() in setOf("oppo", "oneplus", "realme"))
        ) {
            val region = prop("ro.vendor.oplus.regionmark", "ro.vendor.oplus.version")
            val domestic = full?.contains("(CN", true) == true || region.equals("CN", true)
            val overseas = full?.contains("(EX", true) == true || build.startsWith("CPH") ||
                (region != null && !region.equals("CN", true))
            val name = when {
                realme != null || brand.equals("realme", true) -> "realme UI"
                oxygen != null -> "OxygenOS"
                onePlus && !domestic && overseas -> "OxygenOS"
                onePlus && !domestic -> "OPlus"
                else -> "ColorOS"
            }
            // realme UI 的独立版本号与固件号可能使用不同的大版本。
            return format(name, realme ?: full ?: oxygen ?: oplus, full)
        }

        prop("hw_sc.build.platform.version")?.let { return format("HarmonyOS", it, full) }
        prop("ro.build.version.magic", "ro.build.version.magicui")?.let {
            val major = Regex("""\d+""").find(it)?.value?.toIntOrNull()
            val name = if (it.startsWith("MagicOS", true) || (major != null && major >= 7)) "MagicOS" else "Magic UI"
            return format(name, it.dropWhile { ch -> !ch.isDigit() }, full)
        }
        prop("ro.build.version.emui")?.let { return format("EMUI", it.substringAfter("EmotionUI_"), full) }
        val vivo = prop("ro.vivo.os.name")
        val vivoBuild = prop("ro.vivo.os.build.display.id")
        val vivoVersion = prop("ro.vivo.os.version")
        if (vivo != null && vivoVersion != null) {
            val name = when (vivo.lowercase().replace(" ", "")) {
                "origin", "originos" -> "OriginOS"
                "funtouch", "funtouchos" -> "Funtouch OS"
                else -> vivo
            }
            return format(name, vivoVersion)
        }
        prop("ro.build.nubia.rom.name")?.let { return format(it, prop("ro.build.nubia.rom.code")) }
        prop("ro.zui.version")?.let { return format("ZUI", it) }
        prop("ro.build.version.flyme", "ro.flyme.version")?.let { return format("Flyme", it) }
        prop("ro.nothing.version")?.let { return format("Nothing OS", it) }
        val named = namedBuild.find(vivoBuild ?: display) ?: namedBuild.find(build)
        if (named != null) return "${named.groupValues[1]} ${named.groupValues[2]}"
        return display.takeIf { it.isNotBlank() && !it.equals("unknown", true) }
    }

    private fun format(name: String, raw: String?, build: String? = null): String {
        if (raw.isNullOrBlank()) return name
        val value = (if (raw.startsWith(name, true)) raw.drop(name.length) else raw).trimStart(' ', '_', '-', 'V')
        return when {
            build == null || build == value -> "$name $value".trimEnd()
            build.startsWith("$value.") || build.startsWith("$value(") -> "$name $build"
            else -> "$name $value · $build"
        }
    }
}

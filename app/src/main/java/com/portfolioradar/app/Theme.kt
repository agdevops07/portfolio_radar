package com.portfolioradar.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Shades(val background: Long, val card: Long, val inset: Long, val outline: Long, val accent: Long)

enum class ColorTheme(val label: String, val dark: Shades, val light: Shades) {
    OCEAN("Ocean",
        Shades(0xFF0A0D12, 0xFF121720, 0xFF1A2130, 0xFF263042, 0xFF60A5FA),
        Shades(0xFFF6F7FA, 0xFFFFFFFF, 0xFFEEF1F6, 0xFFE2E7F0, 0xFF2563EB)),
    EMERALD("Emerald",
        Shades(0xFF07110E, 0xFF0E1B17, 0xFF15261F, 0xFF22382F, 0xFF34D399),
        Shades(0xFFF4F8F6, 0xFFFFFFFF, 0xFFE8F2EE, 0xFFD5E6DE, 0xFF047857)),
    VIOLET("Violet",
        Shades(0xFF0D0A14, 0xFF171222, 0xFF211A31, 0xFF332947, 0xFFA78BFA),
        Shades(0xFFF8F6FC, 0xFFFFFFFF, 0xFFF0ECF9, 0xFFE3DCF2, 0xFF6D28D9)),
    SUNSET("Sunset",
        Shades(0xFF120D09, 0xFF1D1610, 0xFF292017, 0xFF3D3023, 0xFFFBBF24),
        Shades(0xFFFBF8F3, 0xFFFFFFFF, 0xFFF6EFE3, 0xFFEBE0CD, 0xFFB45309)),
    BLACK("AMOLED",
        Shades(0xFF000000, 0xFF0B0B0C, 0xFF161618, 0xFF262629, 0xFF22D3EE),
        Shades(0xFFFFFFFF, 0xFFFAFAFA, 0xFFF0F0F1, 0xFFE1E1E4, 0xFF0F172A))
}

internal var colorTheme by mutableStateOf(ColorTheme.OCEAN)

internal val shades: Shades get() = if (darkMode) colorTheme.dark else colorTheme.light

/** Decides when market data is due, so screens don't reload it every time they open. */
object Freshness {
    private val times = mutableMapOf<String, Long>()
    var updated by mutableStateOf("")
        private set

    /** Forget everything, so that opening the app loads afresh. */
    fun reset() = times.clear()

    fun due(key: String, force: Boolean): Boolean {
        val at = times[key] ?: return true
        val minutes = AppSettings.marketMinutes
        return force || (minutes > 0 && System.currentTimeMillis() - at >= minutes * 60_000L &&
                Market.needsFetch(at))
    }

    fun done(key: String) {
        times[key] = System.currentTimeMillis()
        updated = SimpleDateFormat("HH:mm", Locale.US).format(Date())
    }
}
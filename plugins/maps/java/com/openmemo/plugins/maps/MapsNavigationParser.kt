package com.openmemo.plugins.maps

import java.util.Calendar
import kotlin.math.ceil

/** What the glasses navigation screen shows (service 0x06 / cmd 0x06, docs/GLASSES_COMMANDS.md). */
data class NaviHud(
    val picId: Int,
    val distanceToNext: String,
    val remainingPercent: Int,
    val remainingDistance: String,
    val remainingTime: String,
    val instruction: String
)

/** Turns Google Maps' ongoing navigation notification into [NaviHud]. Pure; unit-tested. */
object MapsNavigationParser {
    const val GOOGLE_MAPS = "com.google.android.apps.maps"

    // Glasses maneuver icon ids (official app's maneuverToPicId).
    private const val STRAIGHT = 1
    private const val LEFT = 2
    private const val SLIGHT_LEFT = 6
    private const val RIGHT = 15
    private const val SLIGHT_RIGHT = 19
    private const val KEEP_LEFT = 28
    private const val KEEP_RIGHT = 30
    private const val U_TURN = 32
    private const val ARRIVE = 46
    private const val FERRY = 55

    /** Most specific phrases first. English + Spanish + Hebrew Google Maps wording. */
    private val MANEUVERS = listOf(
        listOf("u-turn", "vuelta en u ", "media vuelta", "cambio de sentido", "retorno", "פרסה") to U_TURN,
        listOf("arrive", "destination", "llegarás", "llegaras", "llegaste", "has llegado", "tu destino", "el destino", "הגעת", "היעד") to ARRIVE,
        listOf("ferry", "transbordador", "מעבורת") to FERRY,
        listOf("slight left", "slightly left", "ligeramente a la izquierda", "levemente a la izquierda", "מעט שמאלה", "פנייה קלה שמאלה") to SLIGHT_LEFT,
        listOf("slight right", "slightly right", "ligeramente a la derecha", "levemente a la derecha", "מעט ימינה", "פנייה קלה ימינה") to SLIGHT_RIGHT,
        listOf("keep left", "stay left", "mantente a la izquierda", "mantén la izquierda", "manten la izquierda", "permanece a la izquierda",
            "carril izquierdo", "שמור על שמאל", "הישאר בשמאל", "המשך בשמאל") to KEEP_LEFT,
        listOf("keep right", "stay right", "mantente a la derecha", "mantén la derecha", "manten la derecha", "permanece a la derecha",
            "carril derecho", "שמור על ימין", "הישאר בימין", "המשך בימין") to KEEP_RIGHT,
        listOf("left", "izquierda", "שמאלה") to LEFT,
        listOf("right", "derecha", "ימינה") to RIGHT
    )

    fun maneuverId(instruction: String): Int {
        // Trailing space so "vuelta en u " matches the U-turn but not "vuelta en una cuadra".
        val text = instruction.lowercase() + " "
        return MANEUVERS.firstOrNull { (words, _) -> words.any { text.contains(it) } }?.second ?: STRAIGHT
    }

    /**
     * The glasses print "Enter <rc>", so they expect a road name, not a sentence.
     * "Turn left onto Herzl St" -> "Herzl St"; "פנה שמאלה לרחוב דיזנגוף" -> "רחוב דיזנגוף"; otherwise the instruction.
     */
    fun roadName(instruction: String): String {
        Regex("\\b(?:onto|toward|towards|on)\\s+(.+)$", RegexOption.IGNORE_CASE).find(instruction)?.let { return it.groupValues[1].trim() }
        // "Gira a la derecha en Av. Reforma", "Continúa por Calle 5", "Toma la salida hacia Periférico" -> the road.
        Regex("\\s(?:en|por|hacia)\\s+(?!la\\s+(?:derecha|izquierda)\\b)(.+)$", RegexOption.IGNORE_CASE).find(instruction)?.let { return it.groupValues[1].trim() }
        Regex("(?:^|\\s)[לב]?(רחוב|שדרות|דרך|כביש)\\s+(.+)$").find(instruction)?.let { return "${it.groupValues[1]} ${it.groupValues[2]}".trim() }
        return instruction
    }

    fun formatDistance(meters: Int): String =
        if (meters < 1000) "${meters}m" else String.format(java.util.Locale.US, "%.1fkm", meters / 1000.0)

    /** Minutes until an "Arrive 4:18 pm" / "הגעה ב-16:18" clock time; next day if already passed. */
    fun minutesUntil(arrivalText: String, now: Calendar): Int? {
        val m = Regex("(\\d{1,2}):(\\d{2})\\s*([ap])?\\.?\\s*m?", RegexOption.IGNORE_CASE).find(arrivalText) ?: return null
        var hour = m.groupValues[1].toInt()
        val minute = m.groupValues[2].toInt()
        when (m.groupValues[3].lowercase()) {
            "p" -> if (hour < 12) hour += 12
            "a" -> if (hour == 12) hour = 0
        }
        val arrival = (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (before(now)) add(Calendar.DAY_OF_YEAR, 1)
        }
        return ceil((arrival.timeInMillis - now.timeInMillis) / 60_000.0).toInt().coerceAtLeast(1)
    }

    /**
     * @param title instruction ("Turn left onto Herzl St")
     * @param subText arrival ("Arrive 4:18 pm")
     * @param shortCriticalText distance chip ("300 m"); empty when Maps has none
     * @param progress meters travelled; [progressMax] = route length in meters
     */
    fun parse(title: String, subText: String?, shortCriticalText: String?, progress: Int, progressMax: Int, now: Calendar): NaviHud {
        val remainingMeters = (progressMax - progress).coerceAtLeast(0)
        val percent = if (progressMax > 0) (remainingMeters * 100 / progressMax).coerceIn(0, 100) else 0
        val minutes = subText?.let { minutesUntil(it, now) }
        return NaviHud(
            picId = maneuverId(title),
            distanceToNext = shortCriticalText.orEmpty().replace(" ", ""),
            remainingPercent = percent,
            remainingDistance = if (progressMax > 0) formatDistance(remainingMeters) else "",
            remainingTime = minutes?.let { "${it}min" }.orEmpty(),
            instruction = title.filterNot { Character.getType(it) == Character.FORMAT.toInt() }.trim()
        )
    }
}

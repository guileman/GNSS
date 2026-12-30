package com.topognss.app.gnss

import java.io.IOException

/**
 * Corta la conexión con una explicación cuando el receptor manda, de forma sostenida, un formato que se
 * parece a los admitidos pero no sirve. Una línea suelta puede ser una trama dañada: se exigen varias seguidas.
 */
internal class FormatGuard {
    private var consecutive = 0

    @Throws(IOException::class)
    fun check(line: String) {
        val problem = when {
            line.startsWith("$") -> if ('*' in line) null else "NMEA sin checksum"
            LlhParser.isMetric(line) -> "XYZ o ENU"
            else -> null
        }
        if (problem == null) { consecutive = 0; return }
        if (++consecutive >= LIMIT) throw IOException(
            "El receptor envía $problem, que la app no usa. En Emlid Flow poné el formato de la salida de posición en NMEA."
        )
    }

    private companion object { const val LIMIT = 3 }
}

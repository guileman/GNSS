package com.topognss.app.gnss

/** Calidad de solución según el campo 6 de GGA. */
enum class SolutionType(val code: Int, val label: String) {
    NONE(0, "SIN SOLUCIÓN"),
    SINGLE(1, "SINGLE"),
    DGPS(2, "DGPS"),
    PPS(3, "PPS"),
    FIX(4, "FIX"),
    FLOAT(5, "FLOAT"),
    DEAD_RECKONING(6, "DR"),
    MANUAL(7, "MANUAL"),
    SIMULATION(8, "SIM");

    /** Ranking para filtros: mayor es mejor. */
    val rank: Int get() = when (this) {
        FIX -> 4; FLOAT -> 3; DGPS -> 2; SINGLE, PPS -> 1; else -> 0
    }

    companion object {
        fun fromCode(c: Int) = entries.firstOrNull { it.code == c } ?: NONE
    }
}

enum class ConnectionStatus { DISCONNECTED, CONNECTING, CONNECTED, ERROR }

/** Fotografía inmutable del estado del receptor, publicada por StateFlow. */
data class GnssState(
    val connection: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val connectionLabel: String = "",
    val errorMessage: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    /** Altura sobre el geoide (cota) reportada en GGA. */
    val altitudeMsl: Double? = null,
    val geoidSeparation: Double? = null,
    val solution: SolutionType = SolutionType.NONE,
    val satellites: Int? = null,
    val hdop: Double? = null,
    val pdop: Double? = null,
    val vdop: Double? = null,
    /** Precisión horizontal 1σ combinada (m), desde GST. */
    val hrms: Double? = null,
    /** Precisión vertical 1σ (m), desde GST. */
    val vrms: Double? = null,
    val speedMs: Double? = null,
    val courseDeg: Double? = null,
    val diffAge: Double? = null,
    val utc: String? = null,
    /** % batería si llega en alguna trama propietaria; el RS2 no la emite por NMEA estándar. */
    val batteryPercent: Int? = null,
    val lastEpochMillis: Long = 0L,
    val sentences: Long = 0,
    val badSentences: Long = 0,
    /** Altura elipsoidal recibida directamente (formato LLH); en NMEA se calcula como H + N. */
    val ellipsoidalHeightRaw: Double? = null,
    /** Formato de los datos que manda el receptor: "NMEA" o "LLH" (null hasta recibir algo). */
    val format: String? = null,
) {
    /** Altura elipsoidal h: la recibida en LLH, o H + N desde GGA. */
    val ellipsoidalHeight: Double?
        get() = ellipsoidalHeightRaw ?: if (altitudeMsl != null) altitudeMsl + (geoidSeparation ?: 0.0) else null

    val hasPosition: Boolean get() = lat != null && lon != null && solution != SolutionType.NONE

    /** Hay enlace, posición y datos recientes: la única condición con la que se puede registrar o guiar. */
    fun hasLivePosition(now: Long): Boolean =
        connection == ConnectionStatus.CONNECTED && hasPosition && !isStale(now)

    fun isStale(now: Long, timeoutMs: Long = 3000): Boolean =
        lastEpochMillis == 0L || now - lastEpochMillis > timeoutMs
}

/** Una época de posición (una GGA) con la precisión vigente, usada para promediar. */
data class Epoch(
    val lat: Double,
    val lon: Double,
    val altitudeMsl: Double?,
    val ellipsoidalHeight: Double?,
    val solution: SolutionType,
    val satellites: Int?,
    val hrms: Double?,
    val vrms: Double?,
    val pdop: Double?,
    val timeMillis: Long,
)

/**
 * Integra las sentencias sueltas en un [GnssState]. Una "época" se cierra con cada GGA.
 * GST/GSA suelen llegar después de la GGA del mismo segundo, por lo que la precisión
 * asociada puede corresponder a la época anterior (desfase ≤ 1 época, irrelevante en estático).
 * Si la GST deja de llegar, la precisión se descarta a los [GST_MAX_AGE_MS]: no se arrastra un valor viejo.
 * Clase pura (sin Android) para poder testearla en JVM.
 */
class NmeaAggregator(private val clock: () -> Long = System::currentTimeMillis) {
    var state = GnssState()
        private set
    private var lastGstAt: Long? = null

    /** @return la [Epoch] si la línea cerró una época con posición, si no null. */
    fun accept(line: String): Epoch? {
        // Formato LLH de Emlid (por defecto en la salida de posición del Reach)
        if (!line.startsWith("$")) {
            val l = LlhParser.parse(line)
            if (l == null) {
                state = state.copy(badSentences = state.badSentences + 1)
                return null
            }
            return applyLlh(l)
        }
        when (val r = NmeaParser.parse(line)) {
            is NmeaParser.Result.Invalid -> {
                state = state.copy(badSentences = state.badSentences + 1)
                return null
            }
            is NmeaParser.Result.Ok -> {
                state = state.copy(sentences = state.sentences + 1, format = "NMEA", errorMessage = null)
                return apply(r.sentence)
            }
        }
    }

    private fun applyLlh(l: LlhParser.Llh): Epoch? {
        val now = clock()
        state = state.copy(
            sentences = state.sentences + 1,
            format = "LLH",
            errorMessage = null,
            lat = l.lat, lon = l.lon,
            altitudeMsl = null,          // LLH no trae cota sobre el geoide
            geoidSeparation = null,
            ellipsoidalHeightRaw = l.ellipsoidalHeight,
            solution = l.solution,
            satellites = l.satellites,
            hrms = l.hrms,
            vrms = l.vrms,
            diffAge = l.age,
            utc = l.utc,
            lastEpochMillis = now,
        )
        if (l.solution == SolutionType.NONE) return null
        return Epoch(
            lat = l.lat, lon = l.lon,
            altitudeMsl = null,
            ellipsoidalHeight = l.ellipsoidalHeight,
            solution = l.solution,
            satellites = l.satellites,
            hrms = state.hrms, vrms = state.vrms, pdop = state.pdop,
            timeMillis = now,
        )
    }

    private fun apply(s: NmeaParser.Sentence): Epoch? {
        when (s) {
            is NmeaParser.Gga -> {
                val now = clock()
                val gstFresh = lastGstAt?.let { now - it <= GST_MAX_AGE_MS } ?: false
                state = state.copy(
                    hrms = if (gstFresh) state.hrms else null,
                    vrms = if (gstFresh) state.vrms else null,
                    lat = s.lat, lon = s.lon,
                    altitudeMsl = s.altitudeMsl,
                    geoidSeparation = s.geoidSeparation,
                    solution = SolutionType.fromCode(s.quality),
                    satellites = s.satellites,
                    hdop = s.hdop,
                    diffAge = s.diffAge,
                    utc = s.utc,
                    lastEpochMillis = now,
                )
                if (s.lat == null || s.lon == null || s.quality == 0) return null
                return Epoch(
                    lat = s.lat, lon = s.lon,
                    altitudeMsl = s.altitudeMsl,
                    ellipsoidalHeight = state.ellipsoidalHeight,
                    solution = state.solution,
                    satellites = s.satellites,
                    hrms = state.hrms, vrms = state.vrms, pdop = state.pdop,
                    timeMillis = now,
                )
            }
            is NmeaParser.Gst -> {
                lastGstAt = clock()
                state = state.copy(hrms = s.hrms, vrms = s.sigmaAlt)
            }
            is NmeaParser.Gsa -> state = state.copy(
                pdop = s.pdop ?: state.pdop,
                vdop = s.vdop ?: state.vdop,
            )
            is NmeaParser.Rmc -> if (s.valid) state = state.copy(
                speedMs = s.speedMs ?: state.speedMs,
                courseDeg = s.courseDeg ?: state.courseDeg,
            )
            is NmeaParser.Vtg -> state = state.copy(
                speedMs = s.speedMs ?: state.speedMs,
                courseDeg = s.courseDeg ?: state.courseDeg,
            )
            is NmeaParser.Other -> parseProprietary(s)
        }
        return null
    }

    /**
     * Punto de extensión para tramas propietarias. El Emlid RS2 NO publica la batería por NMEA;
     * si otro equipo o un firmware futuro la envía (p. ej. "$PBAT,85*hh"), se interpreta aquí.
     */
    private fun parseProprietary(s: NmeaParser.Other) {
        if (s.type.contains("BAT")) {
            s.fields.firstNotNullOfOrNull { it.toDoubleOrNull() }?.let { pct ->
                if (pct in 0.0..100.0) state = state.copy(batteryPercent = pct.toInt())
            }
        }
    }

    fun setConnection(status: ConnectionStatus, label: String = state.connectionLabel, error: String? = null) {
        state = if (status == ConnectionStatus.DISCONNECTED || status == ConnectionStatus.CONNECTING) {
            lastGstAt = null
            // El motivo de la última caída sigue a la vista durante los reintentos, hasta que lleguen datos
            val kept = state.errorMessage.takeIf { status == ConnectionStatus.CONNECTING }
            GnssState(connection = status, connectionLabel = label, errorMessage = error ?: kept)
        } else {
            state.copy(connection = status, connectionLabel = label, errorMessage = error ?: state.errorMessage)
        }
    }
}

private const val GST_MAX_AGE_MS = 3000L

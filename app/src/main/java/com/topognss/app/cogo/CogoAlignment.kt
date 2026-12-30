package com.topognss.app.cogo

import kotlin.math.abs

/**
 * Posición de un punto respecto de un eje/alineación (polilínea abierta): [station] = distancia
 * acumulada desde el inicio del eje hasta el punto más cercano del eje, [offset] = desvío lateral
 * (+ derecha, − izquierda mirando en el sentido de avance), [point] = el punto más cercano del eje,
 * [segmentIndex] = tramo del eje donde cae. [beyond] = cuánto falta para el inicio (negativo) o cuánto
 * se pasó del final (positivo), medido a lo largo del primer/último tramo; 0 dentro del eje.
 */
data class AlignmentFix(
    val station: Double,
    val offset: Double,
    val point: P3,
    val segmentIndex: Int,
    val beyond: Double = 0.0,
)

/**
 * Punto más cercano de [p] sobre el eje [path] (polilínea de 2+ puntos), para el replanteo
 * continuo de ejes/alineaciones (caminar sobre una polilínea, p. ej. un eje de cañería o un cordón).
 *
 * Del lado exterior de un quiebre ningún tramo tiene pie de perpendicular: ahí el punto más cercano es
 * el propio vértice, y el desvío es la distancia a él. Antes del inicio o después del final, el desvío
 * sigue siendo lateral a la prolongación del tramo y la distancia sobrante va en [AlignmentFix.beyond].
 * Devuelve null si el eje tiene menos de 2 puntos distintos.
 */
fun nearestOnPolyline(path: List<P3>, p: P3): AlignmentFix? {
    val legs = (0 until path.size - 1).filter { Cogo.horizontalDistance(path[it], path[it + 1]) > 1e-9 }
    var cumulative = 0.0
    var best: AlignmentFix? = null
    var bestDist = Double.MAX_VALUE

    for ((k, i) in legs.withIndex()) {
        val a = path[i]; val b = path[i + 1]
        val len = Cogo.horizontalDistance(a, b)
        val (along, lateral) = Cogo.inverseStationOffset(a, b, p)
        val s = along.coerceIn(0.0, len)
        val foot = Cogo.stationOffset(a, b, s, 0.0)
        val dist = Cogo.horizontalDistance(foot, p)
        if (dist < bestDist - 1e-9) {
            bestDist = dist
            best = when {
                along < 0 && k == 0 -> AlignmentFix(0.0, lateral, foot, i, beyond = along)
                along > len && k == legs.lastIndex -> AlignmentFix(cumulative + len, lateral, foot, i, beyond = along - len)
                along > len -> {
                    // Exterior del quiebre: queda del lado contrario al que gira el eje
                    val turn = Cogo.inverseStationOffset(a, b, path[legs[k + 1] + 1]).second
                    val side = if (abs(turn) > 1e-9) -turn else lateral
                    AlignmentFix(cumulative + len, if (side < 0) -dist else dist, foot, i)
                }
                else -> AlignmentFix(cumulative + s, lateral, foot, i)
            }
        }
        cumulative += len
    }
    return best
}

/** Longitud total de un eje/polilínea. */
fun polylineLength(path: List<P3>): Double = (0 until path.size - 1).sumOf { Cogo.horizontalDistance(path[it], path[it + 1]) }

/** Punto del eje a la estación [station] (distancia acumulada desde el inicio); null si está fuera de rango. */
fun pointAtStation(path: List<P3>, station: Double): P3? {
    if (path.size < 2 || station < -1e-6) return null
    var cumulative = 0.0
    for (i in 0 until path.size - 1) {
        val a = path[i]; val b = path[i + 1]
        val segLen = Cogo.horizontalDistance(a, b)
        if (station <= cumulative + segLen + 1e-9) {
            return Cogo.stationOffset(a, b, (station - cumulative).coerceIn(0.0, segLen), 0.0)
        }
        cumulative += segLen
    }
    return if (abs(station - cumulative) < 1e-6) path.last() else null
}

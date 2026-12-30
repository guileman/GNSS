package com.topognss.app.cogo

import com.topognss.app.geo.normalize180
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Intersección directa: punto donde se cruzan dos visuales (azimuts) lanzadas desde dos
 * puntos conocidos [a] y [b]. Es el método clásico de "intersección angular" para ubicar un
 * punto inaccesible observando su dirección desde dos estaciones conocidas.
 * Devuelve null si las visuales son paralelas o divergen (se cruzarían detrás de alguna estación).
 * Sin cota: dos direcciones horizontales no dicen nada de la altura del punto.
 */
fun intersectionByAzimuths(a: P3, azimuthFromADeg: Double, b: P3, azimuthFromBDeg: Double): P3? {
    val ra = Math.toRadians(azimuthFromADeg)
    val rb = Math.toRadians(azimuthFromBDeg)
    // Dirección unitaria de cada visual en (E,N): (sin az, cos az).
    val dae = sin(ra); val dan = cos(ra)
    val dbe = sin(rb); val dbn = cos(rb)
    // Resolver a.pos + t*da = b.pos + s*db
    val denom = dae * dbn - dan * dbe
    if (abs(denom) < 1e-12) return null // visuales paralelas
    val ex = b.e - a.e; val nx = b.n - a.n
    val t = (ex * dbn - nx * dbe) / denom
    val s = (dan * ex - dae * nx) / denom
    if (t <= 0 || s <= 0) return null // el cruce queda detrás de una de las estaciones
    return P3(a.e + dae * t, a.n + dan * t)
}

/**
 * Intersección por distancias (trilateración/bilateración): punto a distancia [distFromA] de
 * [a] y [distFromB] de [b]. Hay en general dos soluciones simétricas respecto de la recta A-B;
 * se devuelve la de la derecha mirando de A hacia B, salvo que [preferRight] sea falso.
 * Devuelve null si las circunferencias no se cruzan (distancias incompatibles con la base).
 * Sin cota: las distancias horizontales no dicen nada de la altura del punto.
 */
fun intersectionByDistances(a: P3, distFromA: Double, b: P3, distFromB: Double, preferRight: Boolean = true): P3? {
    val d = Cogo.horizontalDistance(a, b)
    if (d < 1e-9) return null
    // Punto a lo largo de la línea A->B, y altura h perpendicular (teorema de Pitágoras generalizado).
    val x = (distFromA * distFromA - distFromB * distFromB + d * d) / (2 * d)
    val h2 = distFromA * distFromA - x * x
    if (h2 < 0) return null // las distancias no permiten que ambas circunferencias se toquen
    val h = sqrt(h2)
    val ue = (b.e - a.e) / d; val un = (b.n - a.n) / d
    // Normal derecha mirando de A hacia B: (un, -ue) (misma convención que Cogo.stationOffset).
    val re = un; val rn = -ue
    val sign = if (preferRight) 1.0 else -1.0
    return P3(a.e + ue * x + re * h * sign, a.n + un * x + rn * h * sign)
}

/**
 * Resección de tres puntos (problema de Pothenot): a partir de los ángulos horizontales medidos
 * desde un punto desconocido P hacia tres puntos conocidos [p1], [p2], [p3], en el orden en que se
 * observan girando el instrumento en sentido HORARIO. [angle12] es el ángulo horario P1-P-P2 y
 * [angle23] el ángulo horario P2-P-P3 (en grados). Es la "estación libre" con estación total, sin
 * medir distancias.
 *
 * Se resuelve por intersección de los círculos de ángulo inscripto (algoritmo ToTal de Pierlot y Van
 * Droogenbroeck), que vale para cualquier posición de P y cualquier orden en planta de los conocidos.
 * El resultado se comprueba volviendo a calcular los ángulos.
 *
 * Devuelve null si los ángulos son imposibles, o si P está sobre el círculo que pasa por los 3
 * conocidos o tan cerca que un error angular mínimo lo mueve mucho ("círculo peligroso").
 * Sin cota: los ángulos horizontales no dicen nada de la altura de la estación.
 */
fun resectionThreePoints(p1: P3, p2: P3, p3: P3, angle12: Double, angle23: Double): P3? {
    if (angle12 <= 0 || angle23 <= 0 || angle12 + angle23 >= 360) return null
    val p = solveResection(p1, p2, p3, angle12, angle23) ?: return null
    val known = listOf(p1, p2, p3)
    val reach = known.maxOf { Cogo.horizontalDistance(p, it) }
    if (known.any { Cogo.horizontalDistance(p, it) < reach * 1e-6 }) return null
    if (!matches(p, p1, p2, angle12) || !matches(p, p2, p3, angle23)) return null

    // Sensibilidad: cuánto se mueve P, relativo al error angular x distancia, al variar los ángulos
    val d = 5.0 / 3600.0
    val expected = reach * Math.toRadians(d)
    for ((d12, d23) in listOf(d to 0.0, -d to 0.0, 0.0 to d, 0.0 to -d, d to -d, -d to d)) {
        val q = solveResection(p1, p2, p3, angle12 + d12, angle23 + d23) ?: return null
        if (Cogo.horizontalDistance(p, q) > MAX_RESECTION_AMPLIFICATION * expected) return null
    }
    return p
}

/** Por encima de esto la geometría es inservible: a 200 m, 5" de error moverían el punto unos 15 cm o más. */
private const val MAX_RESECTION_AMPLIFICATION = 30.0

private fun matches(p: P3, from: P3, to: P3, angleDeg: Double): Boolean =
    abs(normalize180(Cogo.azimuth(p, to) - Cogo.azimuth(p, from) - angleDeg)) < 1e-4

private fun solveResection(p1: P3, p2: P3, p3: P3, angle12: Double, angle23: Double): P3? {
    // Cotangente acotada: con 0° o 180° es infinita (P alineado con dos de los conocidos)
    fun cot(deg: Double) = (1.0 / tan(Math.toRadians(deg))).coerceIn(-1e9, 1e9)
    // Coordenadas relativas a P2. El algoritmo usa ángulos antihorarios: de ahí el signo menos.
    val x1 = p1.e - p2.e; val y1 = p1.n - p2.n
    val x3 = p3.e - p2.e; val y3 = p3.n - p2.n
    val t12 = cot(-angle12); val t23 = cot(-angle23)
    val sum = t12 + t23
    val t31 = if (abs(sum) < 1e-9) return null else (1 - t12 * t23) / sum
    val x12 = x1 + t12 * y1; val y12 = y1 - t12 * x1
    val x23 = x3 - t23 * y3; val y23 = y3 + t23 * x3
    val x31 = (x3 + x1) + t31 * (y3 - y1); val y31 = (y3 + y1) - t31 * (x3 - x1)
    val k31 = x1 * x3 + y1 * y3 + t31 * (x1 * y3 - x3 * y1)
    val det = (x12 - x23) * (y23 - y31) - (y12 - y23) * (x23 - x31)
    if (det == 0.0) return null
    val e = p2.e + k31 * (y12 - y23) / det
    val n = p2.n + k31 * (x23 - x12) / det
    return if (e.isFinite() && n.isFinite()) P3(e, n) else null
}

/** Azimut desde [at] observando hacia [target] (grados, 0-360, igual convención que Cogo.azimuth). */
fun observedAzimuth(at: P3, target: P3): Double = Cogo.azimuth(at, target)

/** Distancia horizontal observada entre dos puntos (misma convención que Cogo.horizontalDistance). */
fun observedDistance(at: P3, target: P3): Double = hypot(target.e - at.e, target.n - at.n)

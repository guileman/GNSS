package com.topognss.app

import com.topognss.app.cogo.Cogo
import com.topognss.app.cogo.HorizontalCurve
import com.topognss.app.cogo.P3
import com.topognss.app.cogo.TraverseLeg
import com.topognss.app.cogo.adjustTraverse
import com.topognss.app.cogo.intersectionByAzimuths
import com.topognss.app.cogo.intersectionByDistances
import com.topognss.app.cogo.nearestOnPolyline
import com.topognss.app.cogo.resectionThreePoints
import com.topognss.app.geo.normalize360
import com.topognss.app.gnss.ConnectionStatus
import com.topognss.app.gnss.FormatGuard
import com.topognss.app.gnss.NmeaAggregator
import com.topognss.app.gnss.NmeaParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

/** Regresiones de la revisión general: cada prueba reproduce una falla que llegó a estar en la app. */
class RevisionFixesTest {

    private fun observe(at: P3, k: List<P3>, err: Double = 0.0) = resectionThreePoints(
        k[0], k[1], k[2],
        normalize360(Cogo.azimuth(at, k[1]) - Cogo.azimuth(at, k[0])) + err,
        normalize360(Cogo.azimuth(at, k[2]) - Cogo.azimuth(at, k[1])) - err,
    )

    // ---------------- Resección ----------------

    @Test fun resectionWithKnownPointsCounterclockwiseInPlan() {
        val station = P3(50.0, -100.0)
        val p = observe(station, listOf(P3(0.0, 0.0), P3(50.0, -20.0), P3(100.0, 0.0)))!!
        assertEquals(50.0, p.e, 1e-4); assertEquals(-100.0, p.n, 1e-4)
    }

    @Test fun resectionWithAlignedKnownPoints() {
        val p = observe(P3(30.0, -80.0), listOf(P3(0.0, 0.0), P3(50.0, 0.0), P3(100.0, 0.0)))!!
        assertEquals(30.0, p.e, 1e-4); assertEquals(-80.0, p.n, 1e-4)
    }

    @Test fun resectionNeverReturnsAWrongPoint() {
        val rnd = Random(1)
        fun q() = P3(5_400_000 + rnd.nextDouble() * 1000, 6_350_000 + rnd.nextDouble() * 1000)
        var solved = 0
        repeat(20_000) {
            val at = q()
            val known = listOf(q(), q(), q()).sortedBy { Cogo.azimuth(at, it) }
            observe(at, known)?.let {
                solved++
                assertEquals(0.0, Cogo.horizontalDistance(at, it), 0.01)
            }
        }
        // Solo se descartan las geometrías malas, no una parte grande de las útiles
        assertTrue("resueltas: $solved", solved > 17_000)
    }

    @Test fun resectionRejectsDangerCircle() {
        fun c(deg: Double) = P3(100 * sin(Math.toRadians(deg)), 100 * cos(Math.toRadians(deg)))
        val known = listOf(c(300.0), c(0.0), c(70.0))
        for (err in listOf(0.0, 5 / 3600.0, -5 / 3600.0)) assertNull(observe(c(180.0), known, err))
    }

    // ---------------- Eje ----------------

    private val bend = listOf(P3(0.0, 0.0), P3(100.0, 0.0), P3(100.0, -100.0)) // al Este y después gira a la derecha

    @Test fun outsideOfABendUsesTheVertex() {
        val f = nearestOnPolyline(bend, P3(100.1, 0.1))!!
        assertEquals(100.0, f.station, 1e-9)
        assertEquals(-Math.sqrt(0.02), f.offset, 1e-9) // exterior de un giro a la derecha = izquierda
        assertEquals(0.0, f.beyond, 0.0)
    }

    @Test fun sharpBendKeepsTheSideOfTheTurn() {
        // Horquilla de 150° a la derecha: el exterior es siempre la izquierda
        val path = listOf(P3(0.0, 0.0), P3(0.0, 100.0), P3(50.0, 13.4))
        assertTrue(nearestOnPolyline(path, P3(0.5, 101.0))!!.offset < 0)
    }

    @Test fun vertexBeatsAFartherSegment() {
        val u = listOf(P3(0.0, 0.0), P3(100.0, 0.0), P3(100.0, -50.0), P3(200.0, -50.0), P3(200.0, 100.0))
        assertEquals(100.0, nearestOnPolyline(u, P3(100.5, 0.5))!!.station, 1e-9)
    }

    @Test fun beyondTheEndsIsReported() {
        val before = nearestOnPolyline(bend, P3(-5.0, 3.0))!!
        assertEquals(0.0, before.station, 1e-9); assertEquals(-5.0, before.beyond, 1e-9); assertEquals(-3.0, before.offset, 1e-9)
        val after = nearestOnPolyline(bend, P3(99.0, -105.0))!!
        assertEquals(200.0, after.station, 1e-9); assertEquals(5.0, after.beyond, 1e-9); assertEquals(1.0, after.offset, 1e-9)
    }

    // ---------------- Intersecciones y cotas ----------------

    @Test fun divergingAzimuthsDoNotIntersect() {
        val a = P3(0.0, 0.0); val b = P3(100.0, 0.0)
        assertNull(intersectionByAzimuths(a, 225.0, b, 135.0))
        val p = intersectionByAzimuths(a, 45.0, b, 315.0)!!
        assertEquals(50.0, p.e, 1e-9); assertEquals(50.0, p.n, 1e-9)
    }

    @Test fun heightsAreNotInvented() {
        val a = P3(0.0, 0.0, 20.0); val b = P3(100.0, 0.0, 30.0)
        assertNull(intersectionByAzimuths(a, 45.0, b, 315.0)!!.z)
        assertNull(intersectionByDistances(a, 60.0, b, 60.0)!!.z)
        assertNull(observe(P3(50.0, -100.0), listOf(a, P3(50.0, 40.0, 25.0), b))!!.z)
        assertNull(Cogo.midpoint(a, P3(100.0, 0.0)).z)
        assertEquals(25.0, Cogo.midpoint(a, b).z!!, 1e-9)
        val curve = HorizontalCurve(a, 0.0, 50.0, 60.0, true)
        assertEquals(20.0, curve.pointAt(0.0).z!!, 1e-9)
        assertNull(curve.pt.z)
        val t = adjustTraverse(a, listOf(TraverseLeg("V1", 0.0, 50.0), TraverseLeg("V2", 90.0, 100.0)), P3(100.0, 50.0, 30.0))
        assertNull(t.vertices[0].adjusted.z)
        assertEquals(30.0, t.vertices[1].adjusted.z!!, 1e-9)
    }

    // ---------------- Datos del receptor ----------------

    private fun cs(body: String) = "$" + body + "*" + "%02X".format(NmeaParser.checksum(body))
    private val gga = "GNGGA,120000.00,3254.0000000,S,06054.0000000,W,4,20,0.6,26.123,M,17.2,M,1.0,0001"
    private val gst = "GNGST,120000.00,,,,,0.008,0.006,0.012"
    private val date = "2026/12/29 20:44:04.000"
    private val tail = "1 20 0.0080 0.0070 0.0150 0.0000 0.0000 0.0000 1.00 99.9"

    @Test fun truncatedSentencesAreRejected() {
        val agg = NmeaAggregator { 1000L }
        val whole = cs(gga)
        for (n in 1 until whole.length - 1) assertNull(agg.accept(whole.substring(0, n)))
        assertNotNull(agg.accept(whole))
        val llh = "$date -32.900000000 -60.900000000 26.1230"
        assertNotNull(agg.accept("$llh $tail"))
        assertNull(agg.accept(llh))
        assertNull(agg.accept("$llh 1 20 0.0080 0.0070 0.0"))
    }

    @Test fun enuAndXyzAreNotTakenAsLatLon() {
        val agg = NmeaAggregator { 1000L }
        assertNull(agg.accept("$date 25.1234 -40.5678 1.2345 $tail"))
        assertNull(agg.accept("$date 2606711.1000 -4683422.2000 -3444444.3000 $tail"))
        assertNull(agg.state.lat)
    }

    @Test fun formatGuardExplainsWrongFormatsButToleratesIsolatedErrors() {
        for (bad in listOf("$date 25.1234 -40.5678 1.2345 $tail", "$" + gga)) {
            val g = FormatGuard()
            repeat(5) { g.check(bad); g.check(bad); g.check(cs(gga)) }
            try {
                repeat(3) { g.check(bad) }
                fail("tendría que cortar")
            } catch (e: IOException) {
                assertTrue(e.message!!.contains("Emlid Flow"))
            }
        }
    }

    @Test fun stalePrecisionIsDropped() {
        var now = 1000L
        val agg = NmeaAggregator { now }
        agg.accept(cs(gst))
        assertEquals(0.010, agg.accept(cs(gga))!!.hrms!!, 1e-9)
        now += 2000
        assertNotNull(agg.accept(cs(gga))!!.hrms)
        now += 2000
        val e = agg.accept(cs(gga))!!
        assertNull(e.hrms); assertNull(e.vrms)
    }

    @Test fun droppedLinkHasNoLivePositionAndKeepsTheReason() {
        val agg = NmeaAggregator { 1000L }
        agg.setConnection(ConnectionStatus.CONNECTED, "R")
        agg.accept(cs(gga))
        assertTrue(agg.state.hasLivePosition(2000L))
        assertFalse(agg.state.hasLivePosition(9000L))
        agg.setConnection(ConnectionStatus.ERROR, "R", "se cortó")
        assertFalse(agg.state.hasLivePosition(1500L))
        agg.setConnection(ConnectionStatus.CONNECTING, "R")
        assertEquals("se cortó", agg.state.errorMessage)
        agg.setConnection(ConnectionStatus.CONNECTED, "R")
        assertEquals("se cortó", agg.state.errorMessage)
        agg.accept(cs(gga))
        assertNull(agg.state.errorMessage)
        agg.setConnection(ConnectionStatus.ERROR, "R", "otra")
        agg.setConnection(ConnectionStatus.DISCONNECTED, "")
        assertNull(agg.state.errorMessage)
    }
}

package com.openmemo.plugins.maps

import org.junit.Assert.assertEquals
import org.junit.Test

class SpanishNavigationTests {
    @Test
    fun spanishManeuvers() {
        assertEquals(15, MapsNavigationParser.maneuverId("Gira a la derecha en Av. Reforma"))
        assertEquals(2, MapsNavigationParser.maneuverId("Gira a la izquierda"))
        assertEquals(6, MapsNavigationParser.maneuverId("Gira ligeramente a la izquierda"))
        assertEquals(30, MapsNavigationParser.maneuverId("Mantente a la derecha en la bifurcación"))
        assertEquals(32, MapsNavigationParser.maneuverId("Da vuelta en U"))
        assertEquals(46, MapsNavigationParser.maneuverId("Tu destino está a la derecha"))
        assertEquals(1, MapsNavigationParser.maneuverId("Continúa recto"))
    }

    @Test
    fun spanishRoadNames() {
        assertEquals("Av. Reforma", MapsNavigationParser.roadName("Gira a la derecha en Av. Reforma"))
        assertEquals("Periférico Sur", MapsNavigationParser.roadName("Continúa por Periférico Sur"))
        assertEquals("Gira a la derecha", MapsNavigationParser.roadName("Gira a la derecha"))
    }

    @Test
    fun distanceToTheTurnInMetres() {
        assertEquals(300, NavigationBridge.metersOf("300m"))
        assertEquals(2400, NavigationBridge.metersOf("2.4km"))
        assertEquals(1200, NavigationBridge.metersOf("1,2 km"))
        assertEquals(804, NavigationBridge.metersOf("0.5 mi"))
        assertEquals(121, NavigationBridge.metersOf("400 ft"))
        assertEquals(null, NavigationBridge.metersOf(""))
    }
}

package com.rfwatch.app.repo

import com.rfwatch.app.data.GeofenceEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeBaselineTest {
    @Test fun homeBaselineIsKeptOnlyForTheSamePlace() {
        val home = GeofenceEntity("home", "Home", 10.0, 20.0, 150.0)
        assertTrue(sameHome(home, 10.0005, 20.0)) // ~56 m
        assertFalse(sameHome(home, 10.01, 20.0)) // ~1.1 km
        assertFalse(sameHome(null, 10.0, 20.0))
    }
}

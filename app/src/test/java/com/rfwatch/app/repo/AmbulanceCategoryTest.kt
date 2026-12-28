package com.rfwatch.app.repo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbulanceCategoryTest {
    @Test fun emsMustBeAWholeWord() {
        assertTrue(isAmbulanceCategory("ambulance & ems · monitor"))
        assertTrue(isAmbulanceCategory("emergency services · ems radio"))
        assertFalse(isAmbulanceCategory("camera / iot candidate · example systems"))
        assertFalse(isAmbulanceCategory("licence-plate camera · example systems"))
    }
}

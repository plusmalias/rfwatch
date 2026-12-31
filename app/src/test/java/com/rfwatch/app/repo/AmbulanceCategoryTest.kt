package com.rfwatch.app.repo

import com.rfwatch.app.ui.isAmbulanceText
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbulanceCategoryTest {
    @Test fun emsMustBeAWholeWord() {
        assertTrue(isAmbulanceText("ambulance & ems · monitor"))
        assertTrue(isAmbulanceText("emergency services · ems radio"))
        assertFalse(isAmbulanceText("camera / iot candidate · example systems"))
        assertFalse(isAmbulanceText("licence-plate camera · example systems"))
    }
}

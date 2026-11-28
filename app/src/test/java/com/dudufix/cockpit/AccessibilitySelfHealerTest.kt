package com.dudufix.cockpit

import com.dudufix.cockpit.service.AccessibilitySelfHealer
import org.junit.Assert.assertEquals
import org.junit.Test

class AccessibilitySelfHealerTest {

    private val full = "com.dudufix.cockpit/com.dudufix.cockpit.service.DudufixSplitAccessibilityService"
    private val short = "com.dudufix.cockpit/.service.DudufixSplitAccessibilityService"

    @Test
    fun insertsIntoNullOrBlankSetting() {
        assertEquals(full, AccessibilitySelfHealer.mergeComponentIntoColonList(null, full, short))
        assertEquals(full, AccessibilitySelfHealer.mergeComponentIntoColonList("  ", full, short))
    }

    @Test
    fun appendsWhilePreservingExistingServices() {
        val existing = "com.example.other/.OtherService:com.another.app/.Svc"
        assertEquals(
            "$existing:$full",
            AccessibilitySelfHealer.mergeComponentIntoColonList(existing, full, short)
        )
    }

    @Test
    fun avoidsDuplicateWhenFullOrShortComponentAlreadyPresent() {
        val withFull = "com.example.other/.OtherService:$full"
        val withShort = "$short:com.example.other/.OtherService"
        assertEquals(withFull, AccessibilitySelfHealer.mergeComponentIntoColonList(withFull, full, short))
        assertEquals(withShort, AccessibilitySelfHealer.mergeComponentIntoColonList(withShort, full, short))
    }

    @Test
    fun removesSelfComponentWhilePreservingOtherServices() {
        val mixed = "com.example.other/.OtherService:$full:com.another.app/.Svc"
        assertEquals(
            "com.example.other/.OtherService:com.another.app/.Svc",
            AccessibilitySelfHealer.removeComponentFromColonList(mixed, "com.dudufix.cockpit")
        )
        val shortOnly = "$short:com.example.other/.OtherService"
        assertEquals(
            "com.example.other/.OtherService",
            AccessibilitySelfHealer.removeComponentFromColonList(shortOnly, "com.dudufix.cockpit")
        )
        assertEquals("", AccessibilitySelfHealer.removeComponentFromColonList(full, "com.dudufix.cockpit"))
    }
}

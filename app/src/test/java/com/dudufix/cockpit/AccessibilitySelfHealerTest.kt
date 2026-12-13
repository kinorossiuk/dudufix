package com.dudufix.cockpit

import com.dudufix.cockpit.receiver.retryBootAccessibilityRecovery
import com.dudufix.cockpit.service.AccessibilitySelfHealer
import kotlinx.coroutines.runBlocking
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
    fun bootRecoveryRechecksAfterAnInitiallyEnabledServiceIsCleared() = runBlocking {
        val other = "com.example.other/.OtherService"
        var services = "$other:$full"
        var elapsed = 0L
        val repairs = mutableListOf<Long>()

        retryBootAccessibilityRecovery(
            repair = {
                val restored = AccessibilitySelfHealer.mergeComponentIntoColonList(services, full, short)
                if (restored != services) repairs.add(elapsed)
                services = restored
            },
            wait = { interval ->
                val next = elapsed + interval
                if (elapsed < 2_500L && next >= 2_500L) services = other
                elapsed = next
            }
        )

        assertEquals(listOf(3_000L), repairs)
        assertEquals("$other:$full", services)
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

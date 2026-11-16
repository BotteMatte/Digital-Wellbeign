package com.example.digitalwellbeign.data.telemetry

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageStatsHelperTest {

    @Test
    fun testDefaultConstants() {
        assertEquals(60_000L, UsageStatsHelper.DEFAULT_LOOKBACK_MS)
        assertEquals(10 * 60_000L, UsageStatsHelper.BOOTSTRAP_LOOKBACK_MS)
        assertTrue(UsageStatsHelper.DEFAULT_MONITORED_PACKAGES.contains("com.instagram.android"))
        assertTrue(UsageStatsHelper.DEFAULT_MONITORED_PACKAGES.contains("com.android.chrome"))
        assertTrue(UsageStatsHelper.DEFAULT_MONITORED_PACKAGES.contains("com.android.settings"))
        assertEquals(3, UsageStatsHelper.DEFAULT_MONITORED_PACKAGES.size)
    }

    @Test
    fun testResetTrackingStateDoesNotCrash() {
        val dummyContext = object : android.content.ContextWrapper(null) {
            override fun getPackageName(): String = "com.example.digitalwellbeign"
            override fun getSystemService(name: String): Any? = null
        }
        val helper = UsageStatsHelper(dummyContext)
        helper.resetTrackingState()
    }

    @Test
    fun testHelperHandlesNullServicesGracefully() {
        val dummyContext = object : android.content.ContextWrapper(null) {
            override fun getPackageName(): String = "com.example.digitalwellbeign"
            override fun getSystemService(name: String): Any? = null
        }

        val helper = UsageStatsHelper(dummyContext)
        // Se AppOpsManager non è disponibile, hasUsageStatsPermission deve restituire false senza crashare
        assertFalse(helper.hasUsageStatsPermission())
        // Se UsageStatsManager non è disponibile, getForegroundSocialPackage deve restituire null senza crashare
        assertNull(helper.getForegroundSocialPackage())
    }

    @Test
    fun testAccessibilityAndInstagramCheckGracefulFallback() {
        val dummyContext = object : android.content.ContextWrapper(null) {
            override fun getPackageName(): String = "com.example.digitalwellbeign"
            override fun getContentResolver(): android.content.ContentResolver {
                throw UnsupportedOperationException("Not mocked in JVM test")
            }
            override fun getPackageManager(): android.content.pm.PackageManager {
                throw UnsupportedOperationException("Not mocked in JVM test")
            }
        }
        val helper = UsageStatsHelper(dummyContext)
        // Quando ContentResolver lancia eccezione, deve restituire false senza crashare
        assertFalse(helper.isAccessibilityServiceEnabled())
        // Quando PackageManager fallisce, deve restituire false
        assertFalse(helper.isInstagramInstalled())
        assertFalse(helper.launchOriginalInstagram())
    }
}

package com.william.radar.nativeapp

import org.junit.Assert.assertTrue
import org.junit.Test

class V081bVersionTest {
    @Test fun version() { assertTrue(BuildConfig.VERSION_CODE >= 47) }   // 0.8.2: exact check moved to V082bVersionTest
}

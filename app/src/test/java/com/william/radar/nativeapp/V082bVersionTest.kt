package com.william.radar.nativeapp

import org.junit.Assert.assertTrue
import org.junit.Test

class V082bVersionTest {
    @Test fun version() { assertTrue(BuildConfig.VERSION_CODE >= 48) }   // 0.8.3: exact check moved to V083bVersionTest
}

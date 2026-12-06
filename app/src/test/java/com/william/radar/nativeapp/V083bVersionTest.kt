package com.william.radar.nativeapp

import org.junit.Assert.assertTrue
import org.junit.Test

class V083bVersionTest {
    @Test fun version() { assertTrue(BuildConfig.VERSION_CODE >= 49) }   // 0.8.4: exact check moved to V084bVersionTest
}

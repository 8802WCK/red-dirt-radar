package com.william.radar.nativeapp

import org.junit.Assert.assertTrue
import org.junit.Test

class V084bVersionTest {
    @Test fun version() { assertTrue(BuildConfig.VERSION_CODE >= 50); assertTrue(BuildConfig.VERSION_NAME >= "0.8.4-beta") }
}

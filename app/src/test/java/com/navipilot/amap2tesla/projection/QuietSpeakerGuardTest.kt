package com.navipilot.amap2tesla.projection

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuietSpeakerGuardTest {

    @Test
    fun shouldMutePhoneSpeaker_mutesOnlyWhenGuardEnabledAndNoExternalOutput() {
        // Given / When / Then
        assertTrue(QuietSpeakerGuard.shouldMutePhoneSpeaker(guardEnabled = true, externalOutputConnected = false))
        assertFalse(QuietSpeakerGuard.shouldMutePhoneSpeaker(guardEnabled = true, externalOutputConnected = true))
        assertFalse(QuietSpeakerGuard.shouldMutePhoneSpeaker(guardEnabled = false, externalOutputConnected = false))
        assertFalse(QuietSpeakerGuard.shouldMutePhoneSpeaker(guardEnabled = false, externalOutputConnected = true))
    }
}

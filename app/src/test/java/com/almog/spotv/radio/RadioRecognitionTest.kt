package com.almog.spotv.radio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RadioRecognitionTest {
    @Test fun cleanIcyFieldsRemainIdentityOnly() {
        assertEquals(RadioTrackIdentity("Carly Rae Jepsen", "Call Me Maybe"),
            RadioRecognition.fromIcy("StreamTitle='Carly Rae Jepsen - Call Me Maybe';StreamUrl='';"))
        assertEquals(RadioTrackIdentity("AC-DC", "Track 12"),
            RadioRecognition.fromIcy("AC-DC – Track 12"))
        assertEquals(RadioTrackIdentity("עידן רייכל", "ממעמקים"),
            RadioRecognition.fromIcy("עידן רייכל — ממעמקים"))
    }

    @Test fun rejectsStationBrandingAdsAndAmbiguousMetadata() {
        assertNull(RadioRecognition.fromIcy("The Example FM", "The Example FM"))
        assertNull(RadioRecognition.fromIcy("THE EXAMPLE-FM — Now playing", "The Example FM"))
        assertNull(RadioRecognition.fromIcy("Commercial Break - Animated Bumper"))
        assertNull(RadioRecognition.fromIcy("פרסומת - מעבר"))
        assertNull(RadioRecognition.fromIcy("Station - Artist - Song"))
        assertNull(RadioRecognition.fromIcy("StreamTitle='Artist - Song"))
        assertNull(RadioRecognition.fromIcy("Artist - http://example.test/track"))
        assertNull(RadioRecognition.fromIcy("123 - 456"))
    }

    @Test fun explicitAnchorsAdvanceOnlyOnTheirMonotonicClockAndExpire() {
        val anchor = requireNotNull(RadioRecognition.anchor(37_250L, 100_000L, RadioPositionSource.TrustedStation))
        assertEquals(37_250L, anchor.positionAt(100_000L))
        assertEquals(39_750L, anchor.positionAt(102_500L))
        assertNull(anchor.positionAt(99_999L))
        assertNull(anchor.positionAt(1_900_001L))
        assertNull(RadioRecognition.anchor(-1L, 100_000L, RadioPositionSource.Manual))
        assertNull(RadioRecognition.anchor(0L, -1L, RadioPositionSource.Manual))
        val max = requireNotNull(RadioRecognition.anchor(Long.MAX_VALUE, 123L, RadioPositionSource.Manual))
        assertNull(max.positionAt(124L))
    }
    @Test fun recognizesObservedStationBrandingWithoutCallingItASongTitle() {
        assertEquals(RadioTrackIdentity("Artist", "A Song"),
            RadioRecognition.fromIcy("A Song by Artist - Classic Vinyl on walmradio.com", "Classic Vinyl HD"))
        assertNull(RadioRecognition.fromIcy("Station promo - Classic Vinyl on walmradio.com", "Classic Vinyl HD"))
    }
    @Test fun listenerCanNameHebrewTrackWithoutCreatingSongTime() {
        assertEquals(RadioTrackIdentity("אביב גפן", "שיר הסמרטוטים"),
            RadioRecognition.fromManual(" אביב גפן ", "שיר הסמרטוטים", "Glglz"))
        assertNull(RadioRecognition.fromManual("Glglz", "News", "Glglz"))
        assertNull(RadioRecognition.fromManual("Artist", "", "Glglz"))
    }
}

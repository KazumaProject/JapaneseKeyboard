package com.kazumaproject.markdownhelperkeyboard.converter.session

import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class KanaKanjiConversionSessionLifecycleTest {

    @Test
    fun closeReleasesAttachedResidentSessionAndRejectsSubsequentInstalls() {
        val engine = mock<KanaKanjiEngine>()
        val state = KanaKanjiEngine.IncrementalSessionState(
            graphState = mock(),
            pathState = mock(),
        )
        whenever(engine.createIncrementalSessionState()).thenReturn(state)

        val firstResident = mock<ConverterNativeBridge.NativeResidentSession>()
        val lateResident = mock<ConverterNativeBridge.NativeResidentSession>()

        val session = KanaKanjiConversionSession(
            engine = engine,
            backend = ConversionBackend.INCREMENTAL_SESSION,
        )

        assertSame(firstResident, state.installResidentSession(firstResident))
        assertFalse(state.isClosed)

        session.close()
        session.close() // idempotent

        assertTrue(state.isClosed)
        assertNull(state.residentSession)
        verify(firstResident, times(1)).close()

        // Installing after close must close and reject the new session immediately.
        assertNull(state.installResidentSession(lateResident))
        assertNull(state.residentSession)
        verify(lateResident, times(1)).close()
    }
}

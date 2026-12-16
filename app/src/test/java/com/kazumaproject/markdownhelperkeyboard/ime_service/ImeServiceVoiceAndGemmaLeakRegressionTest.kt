package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.gemma.runtime.GemmaRuntimeClient
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.FloatingWindowCoordinates
import com.kazumaproject.markdownhelperkeyboard.ime_service.floating_keyboard.FloatingKeyboardPanel
import com.kazumaproject.markdownhelperkeyboard.ime_service.floating_keyboard.FloatingKeyboardWindow
import com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input.SystemVoiceInputPhase
import com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input.SystemVoiceUiState
import com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input.VoiceInputStatusViewController
import com.kazumaproject.markdownhelperkeyboard.mushroom.MushroomTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class ImeServiceVoiceAndGemmaLeakRegressionTest {

    @Test
    fun floatingKeyboardWindowRemovesLegacyLayoutChangeListenerOnDismissApi29() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val themed = ContextThemeWrapper(
            activity,
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
        )
        val anchor = FrameLayout(themed).also { activity.setContentView(it) }
        val binding = FloatingKeyboardLayoutBinding.inflate(LayoutInflater.from(themed))
        val panel = FloatingKeyboardPanel(
            binding = binding,
            onEdit = {},
            onPosition = { _, _, _ -> },
        )

        val listenerInfoBefore = ReflectionHelpers.callInstanceMethod<Any?>(panel, "getListenerInfo")
        val listenersBefore = listenerInfoBefore?.let {
            ReflectionHelpers.getField<ArrayList<*>?>(it, "mOnLayoutChangeListeners")?.size
        } ?: 0

        repeat(5) {
            val window = FloatingKeyboardWindow(panel, 320)
            runCatching { window.showAtLocation(anchor, android.view.Gravity.TOP or android.view.Gravity.LEFT, 0, 0) }
            window.dismiss()
        }

        val listenerInfoAfter = ReflectionHelpers.callInstanceMethod<Any?>(panel, "getListenerInfo")
        val listenersAfter = listenerInfoAfter?.let {
            ReflectionHelpers.getField<ArrayList<*>?>(it, "mOnLayoutChangeListeners")?.size
        } ?: 0

        assertEquals(
            "FloatingKeyboardWindow must not accumulate OnLayoutChangeListeners on reused FloatingKeyboardPanel",
            listenersBefore,
            listenersAfter,
        )
    }

    @Test
    fun voiceInputStatusViewControllerDetachesHostsCleanlyOnAttachHostsNull() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val themed = ContextThemeWrapper(
            activity,
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
        )
        val barHost = FrameLayout(themed)
        val overlayHost = FrameLayout(themed)
        val controller = VoiceInputStatusViewController(
            context = themed,
            onStopClick = {},
            onCancelClick = {},
        )
        controller.attachHosts(barHost, overlayHost)
        controller.render(SystemVoiceUiState(phase = SystemVoiceInputPhase.LISTENING))
        assertTrue(barHost.childCount > 0)

        controller.attachHosts(null, null)
        assertEquals("barHost children must be detached", 0, barHost.childCount)
        assertEquals("overlayHost children must be detached", 0, overlayHost.childCount)
        assertNull(ReflectionHelpers.getField<Any?>(controller, "currentBarHost"))
        assertNull(ReflectionHelpers.getField<Any?>(controller, "currentOverlayHost"))
    }

    @Test
    fun gemmaRuntimeClientUnbindsAndFailsActiveCompletionOnNullBindingAndBindingDied() = runBlocking {
        val unbindCount = AtomicInteger(0)
        val fakeContext = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean = true
            override fun unbindService(conn: ServiceConnection) {
                unbindCount.incrementAndGet()
            }
        }
        val client = GemmaRuntimeClient(fakeContext)
        val serviceBoundField = GemmaRuntimeClient::class.java.getDeclaredField("serviceBound").apply { isAccessible = true }
        val serviceConnField = GemmaRuntimeClient::class.java.getDeclaredField("serviceConnection").apply { isAccessible = true }
        val activeCompletionField = GemmaRuntimeClient::class.java.getDeclaredField("activeCompletion").apply { isAccessible = true }
        val residentConfigField = GemmaRuntimeClient::class.java.getDeclaredField("residentConfig").apply { isAccessible = true }
        val conn = serviceConnField.get(client) as ServiceConnection

        val completion1 = CompletableDeferred<String>()
        serviceBoundField.setBoolean(client, true)
        activeCompletionField.set(client, completion1)
        residentConfigField.set(client, GemmaRuntimeClient.ModelConfig("/tmp/a.gguf", "cpu", ""))

        conn.onNullBinding(null)
        assertEquals(1, unbindCount.get())
        assertFalse(serviceBoundField.getBoolean(client))
        assertNull(activeCompletionField.get(client))
        assertNull(residentConfigField.get(client))
        assertTrue("onNullBinding must fail activeCompletion", completion1.isCancelled || completion1.isCompleted)

        val completion2 = CompletableDeferred<String>()
        serviceBoundField.setBoolean(client, true)
        activeCompletionField.set(client, completion2)
        conn.onBindingDied(null)
        assertEquals(2, unbindCount.get())
        assertFalse(serviceBoundField.getBoolean(client))
        assertNull(activeCompletionField.get(client))
        assertTrue("onBindingDied must fail activeCompletion", completion2.isCancelled || completion2.isCompleted)
    }

    @Test
    fun suggestionAdapterReleaseClearsClipboardBitmapAndDifferList() {
        val adapter = SuggestionAdapter()
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        adapter.setClipboardImagePreview(bitmap)
        assertNotNull(ReflectionHelpers.getField<Bitmap?>(adapter, "clipboardBitmap"))

        adapter.release()
        assertNull("SuggestionAdapter.release() must clear clipboardBitmap", ReflectionHelpers.getField<Bitmap?>(adapter, "clipboardBitmap"))
        assertTrue(
            "SuggestionAdapter.release() must clear lastSubmittedDisplayItems",
            ReflectionHelpers.getField<List<*>>(adapter, "lastSubmittedDisplayItems").isEmpty(),
        )
    }

    @Test
    fun ipcResultReceiversUseWeakReferenceInsteadOfStrongImeServiceCapture() {
        val imeServiceClass = IMEService::class.java
        val handler = Handler(Looper.getMainLooper())
        val service = Robolectric.buildService(IMEService::class.java).get()

        val receiverClasses = listOf(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.GemmaImagePickerResultReceiver",
            "com.kazumaproject.markdownhelperkeyboard.ime_service.MushroomResultReceiver",
            "com.kazumaproject.markdownhelperkeyboard.ime_service.VoicePermissionResultReceiver",
        )
        receiverClasses.forEach { className ->
            val clazz = Class.forName(className)
            val fields = clazz.declaredFields
            assertFalse(
                "$className must not hold a direct strong reference to IMEService",
                fields.any { it.type == imeServiceClass },
            )
            assertTrue(
                "$className must hold WeakReference to IMEService",
                fields.any { it.type == WeakReference::class.java },
            )
        }

        val voiceCtor = Class.forName(receiverClasses[2])
            .getDeclaredConstructor(Handler::class.java, imeServiceClass, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val receiver = voiceCtor.newInstance(handler, service, 1L) as ResultReceiver
        assertNotNull(receiver)

        val mushroomCtor = Class.forName(receiverClasses[1])
            .getDeclaredConstructor(Handler::class.java, imeServiceClass, MushroomTarget::class.java)
            .apply { isAccessible = true }
        assertNotNull(mushroomCtor.newInstance(handler, service, mock<MushroomTarget>()))
    }

    @Test
    fun floatingWindowCoordinatesObserveLegacyOriginReturnsRemovableListener() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = View(activity)
        val coords = FloatingWindowCoordinates(activity.windowManager)
        val listener = coords.observeLegacyOrigin(view, { null }, {})
        assertNotNull("API < 30 must return the registered OnLayoutChangeListener", listener)
        view.removeOnLayoutChangeListener(listener)
    }
}

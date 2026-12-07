package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.view.ContextThemeWrapper
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers as Reflect
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RerankerAnchorSelectionResetTest {
    private val context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext<Context>(),
        R.style.Theme_MarkdownKeyboard,
    )
    private lateinit var service: IMEService

    @Before
    fun setUp() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        preferences.edit().clear().commit()
        AppPreference.init(context)
        service = IMEService().also {
            Reflect.callInstanceMethod<Unit>(
                it,
                "attachBaseContext",
                ClassParameter.from(Context::class.java, context),
            )
            it.appPreference = AppPreference
            Reflect.setField(it, "runtimeInputSharedPreferences", preferences)
        }
    }

    @After
    fun tearDown() {
        listOf("scope", "ioScope").forEach { Reflect.getField<CoroutineScope>(service, it).cancel() }
        Reflect.getField<ExecutorCoroutineDispatcher>(service, "kanaKanjiConversionDispatcher").close()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    @Test
    fun onUpdateSelectionClearsRerankerAnchorWhenEditorEndsComposingAndMovesCursor() {
        Reflect.getField<MutableStateFlow<String>>(service, "_inputString").value = "かんじ"
        Reflect.setField(service, "rerankerAnchorContext", "旧段落の左文脈" to "旧段落の右文脈")

        // Editor ends composing range (-1, -1) and moves cursor to another paragraph.
        service.onUpdateSelection(
            oldSelStart = 5,
            oldSelEnd = 5,
            newSelStart = 42,
            newSelEnd = 42,
            candidatesStart = -1,
            candidatesEnd = -1,
        )

        val anchor = Reflect.getField<Pair<String, String>?>(service, "rerankerAnchorContext")
        assertNull("Stale paragraph context must be cleared when editor moves cursor out of composing", anchor)
    }
}

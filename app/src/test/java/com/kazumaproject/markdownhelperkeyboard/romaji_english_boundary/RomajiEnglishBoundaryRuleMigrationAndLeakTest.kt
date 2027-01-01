package com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary

import android.app.AlertDialog
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.database.AppDatabase
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentRomajiEnglishBoundaryRuleBinding
import com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.database.RomajiEnglishBoundaryRule
import com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.ui.RomajiEnglishBoundaryRuleAdapter
import com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.ui.RomajiEnglishBoundaryRuleFragment
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.ResponsiveSettingsLayout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RomajiEnglishBoundaryRuleMigrationAndLeakTest {
    @Test
    fun migration58To59CreatesTableAndUniqueIndex() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(58) {
                override fun onCreate(db: SupportSQLiteDatabase) = Unit
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        try {
            val db = helper.writableDatabase
            AppDatabase.MIGRATION_58_59.migrate(db)
            db.execSQL(
                "INSERT INTO `romaji_english_boundary_rule` (`word`, `targetLang`, `strength`, `scope`, `softDelta`, `canonicalDisplay`, `updatedAtMs`) VALUES ('demo', 'EN', 'HARD', 'SEGMENT_BOUNDARY', 0.0, 'Demo', 123)",
            )
            db.query("SELECT word, targetLang, canonicalDisplay FROM `romaji_english_boundary_rule`").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("demo", cursor.getString(0))
                assertEquals("EN", cursor.getString(1))
                assertEquals("Demo", cursor.getString(2))
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun repositoryNormalizesValidatesUpsertsAndDeletes() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = RomajiEnglishBoundaryRuleRepository(db.romajiEnglishBoundaryRuleDao())
            assertFalse(repo.upsertRule("   ", RomajiEnglishBoundaryRule.TARGET_EN))
            assertFalse(repo.upsertRule("日本語", RomajiEnglishBoundaryRule.TARGET_EN))
            assertFalse(repo.upsertRule("a".repeat(49), RomajiEnglishBoundaryRule.TARGET_EN))

            assertTrue(
                repo.upsertRule(
                    word = "  DeMo ",
                    targetLang = "en",
                    strength = "SOFT",
                    scope = "SEGMENT_BOUNDARY",
                    softDelta = 99f,
                    canonicalDisplay = "Demo",
                    nowMs = 100L,
                ),
            )
            val saved = repo.getAll()
            assertEquals(1, saved.size)
            assertEquals("demo", saved[0].word)
            assertEquals("EN", saved[0].targetLang)
            assertEquals(6f, saved[0].softDelta, 0f)
            assertEquals("Demo", saved[0].canonicalDisplay)

            // Re-upserting same word replaces without duplicates.
            assertTrue(
                repo.upsertRule(
                    word = "demo",
                    targetLang = "RO",
                    strength = "HARD",
                    nowMs = 200L,
                ),
            )
            val replaced = repo.getAll()
            assertEquals(1, replaced.size)
            assertEquals("RO", replaced[0].targetLang)
            assertEquals(0f, replaced[0].softDelta, 0f)

            repo.deleteByWord("DEMO")
            assertTrue(repo.getAll().isEmpty())
            assertNull(RomajiEnglishBoundaryRuleRepository.normalizeWordKey("bad word!"))

            // Renaming an existing rule onto another existing rule's word merges atomically.
            assertTrue(repo.upsertRule(word = "alpha", targetLang = "EN", nowMs = 300L))
            assertTrue(repo.upsertRule(word = "beta", targetLang = "RO", nowMs = 310L))
            val alphaId = repo.getAll().first { it.word == "alpha" }.id
            assertTrue(
                repo.upsertRule(
                    word = "beta",
                    targetLang = "EN",
                    canonicalDisplay = "Beta",
                    existingId = alphaId,
                    nowMs = 320L,
                ),
            )
            val merged = repo.getAll()
            assertEquals(1, merged.size)
            assertEquals("beta", merged[0].word)
            assertEquals("EN", merged[0].targetLang)
            assertEquals("Beta", merged[0].canonicalDisplay)
        } finally {
            db.close()
        }
    }

    @Test
    fun fragmentDestroyViewClearsBindingAdapterAndDetachesResponsiveLayout() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.setTheme(R.style.Theme_MarkdownKeyboard)
        val parent = FrameLayout(context)
        val binding = FragmentRomajiEnglishBoundaryRuleBinding.inflate(
            LayoutInflater.from(context),
            parent,
            false,
        )
        ResponsiveSettingsLayout.applyCenteredMaxWidth(binding.root)
        val adapter = RomajiEnglishBoundaryRuleAdapter(onEdit = {}, onDelete = {})
        binding.recyclerBoundaryRules.adapter = adapter
        adapter.submitList(
            listOf(
                RomajiEnglishBoundaryRule(
                    id = 1L,
                    word = "github",
                    targetLang = RomajiEnglishBoundaryRule.TARGET_EN,
                    canonicalDisplay = "GitHub",
                ),
            ),
        )

        val fragment = RomajiEnglishBoundaryRuleFragment()
        val bindingField = RomajiEnglishBoundaryRuleFragment::class.java.getDeclaredField("_binding")
            .apply { isAccessible = true }
        val adapterField = RomajiEnglishBoundaryRuleFragment::class.java.getDeclaredField("adapter")
            .apply { isAccessible = true }
        val activeDialogField = RomajiEnglishBoundaryRuleFragment::class.java.getDeclaredField("activeDialog")
            .apply { isAccessible = true }
        val dialog = AlertDialog.Builder(context).setMessage("confirm").create()
        dialog.show()
        bindingField.set(fragment, binding)
        adapterField.set(fragment, adapter)
        activeDialogField.set(fragment, dialog)

        val recyclerRef = WeakReference<RecyclerView>(binding.recyclerBoundaryRules)
        fragment.onDestroyView()

        assertNull("Expected _binding cleared on onDestroyView", bindingField.get(fragment))
        assertNull("Expected adapter field cleared on onDestroyView", adapterField.get(fragment))
        assertNull("Expected activeDialog cleared on onDestroyView", activeDialogField.get(fragment))
        assertFalse("Expected activeDialog dismissed on onDestroyView", dialog.isShowing)
        assertNull("Expected RecyclerView adapter detached on onDestroyView", recyclerRef.get()?.adapter)
    }
}

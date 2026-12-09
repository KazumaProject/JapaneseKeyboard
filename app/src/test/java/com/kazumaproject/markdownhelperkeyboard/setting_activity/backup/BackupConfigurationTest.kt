package com.kazumaproject.markdownhelperkeyboard.setting_activity.backup

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupConfigurationTest {

    @Test
    fun mergedManifestDisablesAllowBackup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val allowBackupEnabled =
            (context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP) != 0
        assertFalse(
            "Android Auto Backup must be disabled via android:allowBackup=\"false\"",
            allowBackupEnabled,
        )
    }

    @Test
    fun dataExtractionRulesExcludeAllDomainsForCloudBackupAndDeviceTransfer() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val expectedDomains = setOf("root", "file", "database", "sharedpref", "external")
        val excludedBySection = mutableMapOf<String, MutableSet<Pair<String?, String?>>>()
        val includedSections = mutableListOf<String>()

        context.resources.getXml(R.xml.data_extraction_rules).use { parser ->
            var currentSection: String? = null
            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name) {
                            "cloud-backup", "device-transfer" -> {
                                currentSection = parser.name
                                excludedBySection.getOrPut(parser.name) { mutableSetOf() }
                            }
                            "exclude" -> {
                                val section = requireNotNull(currentSection) {
                                    "<exclude> must appear inside <cloud-backup> or <device-transfer>"
                                }
                                val domain = parser.getAttributeValue(null, "domain")
                                val path = parser.getAttributeValue(null, "path")
                                excludedBySection.getValue(section).add(domain to path)
                            }
                            "include" -> {
                                includedSections.add(currentSection ?: "root")
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == currentSection) {
                            currentSection = null
                        }
                    }
                }
                eventType = parser.next()
            }
        }

        assertTrue(
            "data_extraction_rules.xml must not contain <include> entries, found in: $includedSections",
            includedSections.isEmpty(),
        )
        assertEquals(setOf("cloud-backup", "device-transfer"), excludedBySection.keys)

        val expectedEntries = expectedDomains.map { it to "." }.toSet()
        assertEquals(expectedEntries, excludedBySection["cloud-backup"])
        assertEquals(expectedEntries, excludedBySection["device-transfer"])
    }
}

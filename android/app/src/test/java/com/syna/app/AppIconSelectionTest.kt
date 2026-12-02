package com.syna.app

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Pure tests for the launcher icon catalog and its manifest wiring. Android's
 * PackageManager cannot be exercised here; [AppIconManager] keeps that logic
 * thin and only accepts catalog entries.
 */
class AppIconSelectionTest {

    @Test
    fun catalogHasExactlySixStableUniqueValues() {
        assertEquals(6, AppIconChoice.entries.size)
        assertEquals(
            AppIconChoice.entries.size,
            AppIconChoice.entries.map { it.storageValue }.toSet().size,
        )
        assertEquals(
            AppIconChoice.entries.size,
            AppIconChoice.entries.map { it.aliasSimpleName }.toSet().size,
        )
        assertEquals(
            AppIconChoice.entries.size,
            AppIconChoice.entries.map { it.label }.toSet().size,
        )
        assertEquals(
            AppIconChoice.entries.size,
            AppIconChoice.aliasSimpleNames.size,
        )
    }

    @Test
    fun labelsMatchTheProductNames() {
        assertEquals(
            listOf(
                "Black · Blend",
                "Black · Melting",
                "White · Blend",
                "White · Wave",
                "Special · Gold",
                "Special · Trans",
            ),
            AppIconChoice.entries.map { it.label },
        )
    }

    @Test
    fun defaultAliasAndStorageValueAreStable() {
        assertEquals(AppIconChoice.BLACK_MELTING, AppIconChoice.DEFAULT)
        assertEquals("black_melting", AppIconChoice.DEFAULT.storageValue)
        assertEquals("LauncherBlackMelting", AppIconChoice.DEFAULT.aliasSimpleName)
    }

    @Test
    fun aliasNamesAreValidDistinctJavaIdentifiers() {
        val pattern = Regex("[A-Za-z][A-Za-z0-9_]*")
        for (choice in AppIconChoice.entries) {
            assertTrue(
                "Alias ${choice.aliasSimpleName} is not a valid simple class name",
                pattern.matches(choice.aliasSimpleName),
            )
            assertTrue("Alias must not be MainActivity", choice.aliasSimpleName != "MainActivity")
            assertEquals(
                "com.syna.app.${choice.aliasSimpleName}",
                appIconAliasClassName("com.syna.app", choice),
            )
        }
    }

    @Test
    fun lookupsAreExactAndRejectUntrustedValues() {
        assertNull(AppIconChoice.fromStorageValue(null))
        assertNull(AppIconChoice.fromStorageValue(""))
        assertNull(AppIconChoice.fromStorageValue("Black_blend"))
        assertNull(AppIconChoice.fromStorageValue(" black_blend"))
        assertNull(AppIconChoice.fromStorageValue("black_blend.extra"))
        assertEquals(
            AppIconChoice.BLACK_BLEND,
            AppIconChoice.fromStorageValue("black_blend"),
        )

        assertNull(
            AppIconChoice.fromAliasSimpleName("com.syna.app.LauncherBlackBlend"),
        )
        assertNull(AppIconChoice.fromAliasSimpleName("LauncherBlackBlend "))
        assertNull(AppIconChoice.fromAliasSimpleName("MainActivity"))
        assertEquals(
            AppIconChoice.WHITE_WAVE,
            AppIconChoice.fromAliasSimpleName("LauncherWhiteWave"),
        )
    }

    @Test
    fun storedChoiceWinsOnlyWhileItsAliasIsEnabled() {
        assertEquals(
            AppIconChoice.WHITE_WAVE,
            resolveAppIconChoice("white_wave", setOf("LauncherWhiteWave")),
        )
        assertEquals(
            AppIconChoice.SPECIAL_GOLD,
            resolveAppIconChoice(
                "special_gold",
                setOf("LauncherBlackMelting", "LauncherSpecialGold"),
            ),
        )
    }

    @Test
    fun inconsistentStateFallsBackToTheDefaultAlias() {
        assertEquals(
            AppIconChoice.BLACK_MELTING,
            resolveAppIconChoice(null, setOf("LauncherBlackMelting")),
        )
        assertEquals(
            AppIconChoice.BLACK_MELTING,
            resolveAppIconChoice(null, emptySet()),
        )
        assertEquals(
            AppIconChoice.BLACK_MELTING,
            resolveAppIconChoice("white_wave", setOf("LauncherBlackMelting")),
        )
        assertEquals(
            AppIconChoice.BLACK_MELTING,
            resolveAppIconChoice("white_wave", emptySet()),
        )
        assertEquals(
            AppIconChoice.BLACK_MELTING,
            resolveAppIconChoice("unknown", setOf("LauncherWhiteWave")),
        )
    }

    @Test
    fun manifestDeclaresOneAliasAndOneEnabledDefaultPerChoice() {
        val manifestFile = manifestFile()
        val application = parse(manifestFile)
            .children("application")
            .single()

        val aliases = application.children("activity-alias")
        assertEquals(AppIconChoice.entries.size, aliases.size)

        val byAlias = aliases.associateBy { it.simpleNameAttribute("name") }
        assertEquals(AppIconChoice.aliasSimpleNames, byAlias.keys)

        for (choice in AppIconChoice.entries) {
            val alias = byAlias.getValue(choice.aliasSimpleName)
            assertEquals(
                "Alias ${choice.aliasSimpleName} must target MainActivity",
                "MainActivity",
                alias.simpleNameAttribute("targetActivity"),
            )
            assertEquals("true", alias.attr("exported"))
            assertEquals("@string/app_name", alias.attr("label"))
            assertEquals("@mipmap/ic_launcher_${choice.storageValue}", alias.attr("icon"))
            assertEquals(1, alias.launcherFilterCount())

            val enabled = alias.attr("enabled")?.toBooleanStrictOrNull() ?: true
            assertEquals(
                "Only ${AppIconChoice.DEFAULT.aliasSimpleName} may be enabled by default",
                choice == AppIconChoice.DEFAULT,
                enabled,
            )

            val resourceName = alias.attr("icon")!!.removePrefix("@mipmap/")
            assertTrue(
                "Missing adaptive icon $resourceName.xml",
                File(manifestFile.parentFile, "res/mipmap-anydpi-v26/$resourceName.xml").isFile,
            )
            assertTrue(
                "Missing adaptive foreground for $resourceName",
                File(
                    manifestFile.parentFile,
                    "res/drawable-nodpi/ic_launcher_${choice.storageValue}_foreground.png",
                ).isFile,
            )
            for (density in listOf("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")) {
                assertTrue(
                    "Missing $density legacy icon for $resourceName",
                    File(
                        manifestFile.parentFile,
                        "res/mipmap-$density/ic_launcher_${choice.storageValue}.png",
                    ).isFile,
                )
            }
        }

        assertEquals(
            1,
            aliases.count { (it.attr("enabled")?.toBooleanStrictOrNull() ?: true) },
        )
    }

    @Test
    fun adaptiveIconsReferenceTheirVariantLayers() {
        val manifestFile = manifestFile()
        for (choice in AppIconChoice.entries) {
            val icon = parse(
                File(
                    manifestFile.parentFile,
                    "res/mipmap-anydpi-v26/ic_launcher_${choice.storageValue}.xml",
                ),
            )
            assertEquals(
                "@color/syna_icon_${choice.storageValue}_background",
                icon.children("background").single().attr("drawable"),
            )
            assertEquals(
                "@drawable/ic_launcher_${choice.storageValue}_foreground",
                icon.children("foreground").single().attr("drawable"),
            )
        }
    }

    @Test
    fun defaultAppIconMirrorsBlackMelting() {
        val manifestFile = manifestFile()
        val icon = parse(
            File(manifestFile.parentFile, "res/mipmap-anydpi-v26/ic_launcher.xml"),
        )
        assertEquals(
            "@color/syna_icon_black_melting_background",
            icon.children("background").single().attr("drawable"),
        )
        assertEquals(
            "@drawable/ic_launcher_black_melting_foreground",
            icon.children("foreground").single().attr("drawable"),
        )
    }

    @Test
    fun mainActivityHasNoLauncherFilterButShareFiltersRemain() {
        val application = parse(manifestFile())
            .children("application")
            .single()
        val mainActivity = application
            .children("activity")
            .single { it.simpleNameAttribute("name") == "MainActivity" }

        assertEquals("true", mainActivity.attr("exported"))
        assertEquals(0, mainActivity.launcherFilterCount())
        assertTrue(mainActivity.attr("name") != null)

        val sendFilters = mainActivity.children("intent-filter").filter { filter ->
            filter.children("action").any {
                it.attr("name") == "android.intent.action.SEND"
            }
        }
        assertEquals(2, sendFilters.size)
        val shortcutsMetaData = mainActivity.children("meta-data").any {
            it.attr("name") == "android.app.shortcuts" &&
                it.attr("resource") == "@xml/shortcuts"
        }
        assertTrue("Static shortcuts metadata must stay on MainActivity", shortcutsMetaData)
        assertFalse(mainActivity.attr("name").isNullOrBlank())
    }

    private fun manifestFile(): File {
        val candidates = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("AndroidManifest.xml not found from ${File(".").absolutePath}")
    }

    private fun parse(file: File): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        return factory.newDocumentBuilder().parse(file).documentElement
    }

    private fun Element.children(tag: String): List<Element> =
        (0 until childNodes.length).mapNotNull { index ->
            (childNodes.item(index) as? Element)?.takeIf { it.tagName == tag }
        }

    private fun Element.attr(name: String): String? =
        getAttributeNS(ANDROID_NAMESPACE, name).takeIf { it.isNotEmpty() }

    private fun Element.simpleNameAttribute(name: String): String? =
        attr(name)?.substringAfterLast('.')

    private fun Element.launcherFilterCount(): Int =
        children("intent-filter").count { filter ->
            filter.children("action").any {
                it.attr("name") == "android.intent.action.MAIN"
            } && filter.children("category").any {
                it.attr("name") == "android.intent.category.LAUNCHER"
            }
        }

    private companion object {
        const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
    }
}

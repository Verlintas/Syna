package com.syna.app.ui.next

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The token audit.
 *
 * This test is intentionally blunt: if a control in `ui/next` constructs a
 * colour, or imports a Material control, the milestone fails. The only place
 * hex colours are allowed is `ui/next/theme/`, where the palettes live.
 */
class TokenAuditTest {
    private val sourceRoot: File = sequenceOf(
        File("src/main/java/com/syna/app/ui/next"),
        File("android/app/src/main/java/com/syna/app/ui/next"),
        File("../app/src/main/java/com/syna/app/ui/next"),
    ).firstOrNull { it.isDirectory }
        ?: error("Cannot locate ui/next source root from ${File(".").absolutePath}")

    private val kotlinFiles: List<File> = sourceRoot.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .toList()

    private val forbiddenMaterialControls = listOf(
        "Button",
        "TextField",
        "Switch",
        "Checkbox",
        "RadioButton",
        "Chip",
        "TabRow",
        "NavigationBar",
        "NavigationRail",
        "ModalBottomSheet",
        "BottomSheet",
        "AlertDialog",
        "DropdownMenu",
        "Snackbar",
        "Slider",
        "Scaffold",
        "Surface",
        "IconButton",
        "Card",
        "ListItem",
        "SegmentedButton",
        "FloatingActionButton",
        "OutlinedButton",
        "TextButton",
        "FilledTonalButton",
        "TopAppBar",
    )

    @Test
    fun sourceRootContainsTheKit() {
        assertTrue("No Kotlin files found under $sourceRoot", kotlinFiles.size > 20)
        assertTrue(kotlinFiles.any { it.path.contains("/theme/") })
        assertTrue(kotlinFiles.any { it.path.contains("/controls/") })
    }

    @Test
    fun colourLiteralsExistOnlyInTheme() {
        var themeLiterals = 0
        for (file in kotlinFiles) {
            val text = file.readText()
            val isTheme = file.path.contains("/theme/")
            val count = Regex("""Color\(0x""").findAll(text).count()
            if (isTheme) {
                themeLiterals += count
            } else {
                assertTrue(
                    "Colour literal in ${file.relativeTo(sourceRoot)}",
                    count == 0,
                )
                assertFalse(
                    "Named legacy accent in ${file.relativeTo(sourceRoot)}",
                    Regex("""Glass(Coral|Mint|Cyan)""").containsMatchIn(text),
                )
                assertFalse(
                    "White/black colour literal in ${file.relativeTo(sourceRoot)}",
                    Regex("""Color\.(White|Black|Transparent)""").containsMatchIn(text),
                )
            }
        }
        assertTrue("Theme palette appears to be empty", themeLiterals >= 40)
    }

    @Test
    fun noMaterialControlsOrThemeAreUsed() {
        val controlPattern = Regex(
            """import androidx\.compose\.material3\.(${forbiddenMaterialControls.joinToString("|")})(\b|\.)""",
        )
        val materialPattern = Regex("""import androidx\.compose\.material\.(?!icons)""")
        for (file in kotlinFiles) {
            val text = file.readText()
            val relative = file.relativeTo(sourceRoot)
            assertFalse(
                "Material control import in $relative",
                controlPattern.containsMatchIn(text),
            )
            assertFalse(
                "Material (non-icons) import in $relative",
                materialPattern.containsMatchIn(text),
            )
            assertFalse(
                "MaterialTheme in $relative",
                text.contains("MaterialTheme"),
            )
        }
    }

    @Test
    fun newKitDoesNotDependOnFrozenV6() {
        for (file in kotlinFiles) {
            val text = file.readText()
            assertFalse(
                "ui.glass dependency in ${file.relativeTo(sourceRoot)}",
                text.contains("com.syna.app.ui.glass"),
            )
        }
    }

    @Test
    fun everyControlIsWiredToAThemeLocal() {
        val controls = kotlinFiles.filter { it.path.contains("/controls/") }
        val themeUsers = controls.filter { file ->
            val text = file.readText()
            text.contains("LocalSynaColors") ||
                text.contains("LocalSynaTypography") ||
                text.contains("LocalSynaSpacing") ||
                text.contains("LocalSynaAccent")
        }
        assertTrue(
            "Controls without a token dependency: " +
                controls.filterNot { it in themeUsers }.joinToString { it.name },
            themeUsers.size >= controls.size - 1,
        )
    }
}

package com.kubekubedashdash.ui.components

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every dropdown goes through [KdDropdownMenu], the one place that gives a menu the fill and the edge
 * of the active style. A file that imports Material's `DropdownMenu` itself would draw a menu with no
 * visible edge under an outlined-menu style. Read-only: it never writes anything.
 */
class DropdownMenuGuardTest {

    @Test
    fun `only KdDropdownMenu imports Material's DropdownMenu`() {
        val root = File("src/desktopMain/kotlin").takeIf { it.isDirectory } ?: File("composeApp/src/desktopMain/kotlin")
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(files.size >= 250, "suspiciously few main sources (${files.size}) under ${root.path}")
        val importers = files
            .filter { file -> file.useLines { lines -> lines.any(::importsRawDropdownMenu) } }
            .map { it.relativeTo(root).invariantSeparatorsPath }
        assertEquals(listOf("com/kubekubedashdash/ui/components/KdDropdownMenu.kt"), importers, "use KdDropdownMenu instead of Material's DropdownMenu")
    }

    @Test
    fun `the import check sees a plain, an aliased and a wildcard import, and nothing else`() {
        assertTrue(importsRawDropdownMenu("import androidx.compose.material3.DropdownMenu"))
        assertTrue(importsRawDropdownMenu("import androidx.compose.material3.DropdownMenu as M3Menu"))
        assertTrue(importsRawDropdownMenu("import androidx.compose.material3.*"))
        assertTrue(!importsRawDropdownMenu("import androidx.compose.material3.DropdownMenuItem"))
        assertTrue(!importsRawDropdownMenu("import com.kubekubedashdash.ui.components.KdDropdownMenu"))
    }

    private fun importsRawDropdownMenu(line: String): Boolean = RAW_IMPORT.matches(line.trim())

    private companion object {
        val RAW_IMPORT = Regex("""import androidx\.compose\.material3\.(DropdownMenu(\s+as\s+\w+)?|\*)""")
    }
}

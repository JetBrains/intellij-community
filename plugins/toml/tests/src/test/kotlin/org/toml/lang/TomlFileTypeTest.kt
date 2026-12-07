/*
 * Use of this source code is governed by the MIT license that can be
 * found in the LICENSE file.
 */

package org.toml.lang

import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.toml.lang.psi.TomlFileType

@TestApplication
class TomlFileTypeTest {
    private val projectFixture = codeInsightProjectFixture()
    private val myFixture by codeInsightFixture(projectFixture)

    @Test
    fun `test toml file by extension`(): Unit = doTest("example.toml")
    @Test
    fun `test Cargo lock`(): Unit = doTest("Cargo.lock")
    @Test
    fun `test Cargo toml orig`(): Unit = doTest("Cargo.toml.orig")
    @Test
    fun `test Gopkg lock`(): Unit = doTest("Gopkg.lock")
    @Test
    fun `test PDM lock file`(): Unit = doTest("pdm.lock")
    @Test
    fun `test Pipfile`(): Unit = doTest("Pipfile")
    @Test
    fun `test Poetry lock file`(): Unit = doTest("poetry.lock")
    @Test
    fun `test Cargo config`(): Unit = doTest(".cargo/config")

    private fun doTest(path: String) {
        val root = myFixture.findFileInTempDir(".")
        val dirPath = path.substringBeforeLast(VfsUtil.VFS_SEPARATOR_CHAR)
        val fileName = path.substringAfterLast(VfsUtil.VFS_SEPARATOR_CHAR)
        val file = runWriteAction {
            val dir = VfsUtil.createDirectoryIfMissing(root, dirPath)
            dir.createChildData(this, fileName).also {
                VfsUtil.saveText(it, "a = 123")
            }
        }
        assertEquals(TomlFileType, file.fileType)
    }
}

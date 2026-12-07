/*
 * Use of this source code is governed by the MIT license that can be
 * found in the LICENSE file.
 */

package org.toml.ide.folding

import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import org.toml.TestCase
import org.toml.getTomlTestsResourcesPath

@TestApplication
class TomlFoldingBuilderTest {
    private val projectFixture = codeInsightProjectFixture()
    private val myFixture by codeInsightFixture(projectFixture)

    private val testDataPath = getTomlTestsResourcesPath().resolve("org/toml/ide/folding/fixtures").toString()
    private lateinit var testName: String

    @BeforeEach
    fun setUpTestName(testInfo: TestInfo) {
        testName = TestCase.camelOrWordsToSnake(PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true))
    }

    @Test
    fun `test table`(): Unit = doTest()
    @Test
    fun `test array table`(): Unit = doTest()
    @Test
    fun `test inline table`(): Unit = doTest()
    @Test
    fun `test array`(): Unit = doTest()
    @Test
    fun `test custom regions`(): Unit = doTest()

    private fun doTest() {
        val fileName = "$testName.toml"
        myFixture.testFolding("$testDataPath/$fileName")
    }
}

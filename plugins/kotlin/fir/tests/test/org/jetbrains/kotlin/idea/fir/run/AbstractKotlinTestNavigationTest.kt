// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.run

import com.intellij.execution.testframework.JavaTestLocator
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.search.GlobalSearchScope
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import java.io.File

/**
 * Configures the test file and the files `<name>.*.kt` and `<name>.*.java` next to it.
 * Then it finds the location of the `// PROTOCOL:` and `// PATH:` directives with [JavaTestLocator],
 * and compares the name of the found declaration with the `// RESULT:` directive.
 */
abstract class AbstractKotlinTestNavigationTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(filePath: String) {
        val testDataFile = File(filePath)

        val mainFileName = testDataFile.name
        val mainFileBaseName = FileUtil.getNameWithoutExtension(mainFileName)
        val extraFiles = testDataFile.parentFile.listFiles { _, name ->
            name != mainFileName && name.startsWith("$mainFileBaseName.") && (name.endsWith(".kt") || name.endsWith(".java"))
        } ?: emptyArray()

        (extraFiles + testDataFile).associateBy { myFixture.configureByFile(it.name) }
        val fileText = runReadAction { myFixture.file.text }
        val protocol = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// PROTOCOL: ")!!
        val path = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// PATH: ")!!
        val result = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// RESULT: ")!!

        val project = myFixture.project
        val elementName = runReadAction {
            val location = JavaTestLocator.INSTANCE.getLocation(
                protocol,
                path,
                project,
                GlobalSearchScope.projectScope(project)
            )
            assertThat(location).isNotEmpty()
            val element = location.first().psiElement.unwrapped as? KtNamedDeclaration
            assertNotNull(element)
            element!!.name
        }
        assertEquals(elementName, result)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}

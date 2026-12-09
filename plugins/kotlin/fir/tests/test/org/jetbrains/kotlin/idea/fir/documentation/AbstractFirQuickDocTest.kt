// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.documentation

import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.openapi.application.runReadAction
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.editor.quickDoc.doQuickDocTest
import org.jetbrains.kotlin.idea.editor.quickDoc.quickDocInfoDirectives
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import java.io.File

/**
 * Runs the quick documentation tests of [doQuickDocTest] with the K2 documentation targets, on a module with the Kotlin runtime.
 * The `// K2_INFO:` lines of a test file replace its `// INFO:` lines.
 * A test file in a subdirectory of `misc` gets the files of `misc/dependencies` in the project.
 */
abstract class AbstractFirQuickDocTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        val miscDirectory = File(path).parentFile.parentFile
        if (miscDirectory.name.equals("misc")) {
            File(miscDirectory, "dependencies").listFiles().forEach {
                myFixture.addFileToProject(it.name, it.readText())
            }
        }
        doQuickDocTest(myFixture, path, doc = ::getDoc, directives = ::getDirectives)
    }

    private fun getDirectives(textData: String): List<String> {
        val directives = InTextDirectivesUtils.findLinesWithPrefixesRemoved(textData, false, true, "K2_INFO:")
        if (directives.isNotEmpty()) return directives
        return quickDocInfoDirectives(textData)
    }

    private fun getDoc(): String? {
        val target = runReadAction {
            IdeDocumentationTargetProvider.getInstance(myFixture.project)
                .documentationTargets(myFixture.editor, myFixture.file, myFixture.editor.caretModel.offset).firstOrNull()
                ?.createPointer()
        } ?: return null
        return computeDocumentationBlocking(target)?.html?.let(::removeBaseUrl)
    }

    // The Java documentation of a file on disk starts with a base URL, and its relative links resolve against it.
    // The JUnit 3 files were in `temp:///`, which has no base URL, so the expected data has neither.
    private fun removeBaseUrl(html: String): String {
        val match = BASE_URL_PROLOGUE.find(html) ?: return html
        val baseDirectoryUrl = match.groupValues[1].substringBeforeLast('/') + "/"
        return html.replace(match.value, "").replace(baseDirectoryUrl, "")
    }

    private companion object {
        val BASE_URL_PROLOGUE = Regex("""<html><head><base href="([^"]*)"></head><body>""")
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

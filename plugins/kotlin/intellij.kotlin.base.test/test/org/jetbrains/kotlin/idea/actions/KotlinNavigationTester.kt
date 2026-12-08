// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.actions

import com.intellij.codeInsight.navigation.GotoTargetHandler
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiFile
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.PathUtil
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.navigation.NavigationTestUtils
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import java.io.File

/**
 * Runs a goto test on [fixture].
 *
 * The main file of a test holds `<caret>`. The other files of the directory that start with `<name>.` and end with `.kt`, `.java`
 * or `.xml` are the extra files of the test. The tester compares the targets of [getSourceAndTargetElements] with the `// REF:` directives
 * of the main file. A file target `/src.<name>` is the file `<name>` next to the main file.
 * [configureExtra] gets the base name and the text of the main file before the configuration of the files.
 *
 * The tester configures the files and runs the checks on the EDT.
 */
@TestOnly
class KotlinNavigationTester(
    private val fixture: CodeInsightTestFixture,
    private val getSourceAndTargetElements: (editor: Editor, file: PsiFile) -> GotoTargetHandler.GotoData?,
    private val configureExtra: (mainFileBaseName: String, mainFileText: String) -> Unit = { _, _ -> },
) {
    /**
     * Runs the test of the main file [path].
     */
    fun doTest(path: String) {
        val mainFile = File(path)
        val fileText = FileUtil.loadFile(mainFile, true)

        runInEdtAndWait {
            try {
                ConfigLibraryUtil.configureLibrariesByDirective(fixture.module, fileText)

                fixture.testDataPath = mainFile.parent

                val mainFileName = mainFile.name
                val mainFileBaseName = mainFileName.substring(0, mainFileName.indexOf('.'))
                configureExtra(mainFileBaseName, fileText)
                mainFile.parentFile.listFiles { _, name ->
                    name != mainFileName && name.startsWith("$mainFileBaseName.") && (name.endsWith(".kt") || name.endsWith(".java") || name.endsWith(
                        ".xml"
                    ))
                }.forEach { fixture.configureByFile(it.name) }
                val file = fixture.configureByFile(mainFileName)

                NavigationTestUtils.assertGotoDataMatching(
                    fixture.editor,
                    getSourceAndTargetElements(fixture.editor, file),
                    false,
                    expectedReferences(fixture.editor.document.text, file),
                )
            } finally {
                ConfigLibraryUtil.unconfigureLibrariesByDirective(fixture.module, fileText)
            }
        }
    }

    /**
     * Returns the `// REF:` targets of [documentText]. In a file target `/src.<name>`, `/src` becomes the directory of [file].
     */
    private fun expectedReferences(documentText: String, file: PsiFile): List<String> {
        val lightSourceRoot = PathUtil.toSystemDependentName("/src")
        val sourceRoot = PathUtil.toSystemDependentName(file.virtualFile.parent.path)
        return NavigationTestUtils.getExpectedReferences(documentText, "// REF:")
            .map { if (it.startsWith("$lightSourceRoot.")) sourceRoot + it.removePrefix(lightSourceRoot) else it }
            .sorted()
    }
}

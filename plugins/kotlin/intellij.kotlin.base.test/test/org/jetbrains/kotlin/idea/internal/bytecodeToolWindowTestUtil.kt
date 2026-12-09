// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.internal

import com.intellij.openapi.application.readAction
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.jvm.shared.bytecode.BytecodeGenerationResult
import org.jetbrains.kotlin.idea.jvm.shared.bytecode.KotlinBytecodeToolWindow
import org.jetbrains.kotlin.psi.KtFile
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the bytecode tool window test of the directory [testPath] on [fixture].
 * The test configures the files of the directory and the main file `<name>.kt`, and generates the bytecode of the main file.
 * The generation must give bytecode, not an error. The `// INLINE: false` directive disables the inlining.
 */
@TestOnly
fun doBytecodeToolWindowTest(fixture: CodeInsightTestFixture, testPath: String) {
    val mainDir = File(testPath)
    val mainFileName = mainDir.name + ".kt"
    mainDir.listFiles { _, name -> name != mainFileName }.forEach { fixture.configureByFile(testPath + "/" + it.name) }

    val mainFileText = File("$testPath/$mainFileName").readText()
    fixture.configureByText(KotlinFileType.INSTANCE, mainFileText)

    val file = fixture.file as KtFile

    val bytecode = timeoutRunBlocking(timeout = 1.minutes) {
        readAction {
            KotlinBytecodeToolWindow.getBytecodeForFile(file, showOffsets = false) {
                if (InTextDirectivesUtils.getPrefixedBoolean(mainFileText, "// INLINE:") == false) {
                    disableInline(true)
                }
            }
        }
    }

    assert(bytecode is BytecodeGenerationResult.Bytecode) {
        "Exception failed during compilation:\n$bytecode"
    }
}

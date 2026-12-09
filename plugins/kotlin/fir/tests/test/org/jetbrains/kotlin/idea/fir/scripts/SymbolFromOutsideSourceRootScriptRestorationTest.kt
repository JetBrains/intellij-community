// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.scripts

import com.intellij.openapi.application.readAction
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.psi.PsiManager
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.name
import org.jetbrains.kotlin.analysis.api.symbols.pointers.restoreSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.findDescendantOfType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

@TestApplication
class SymbolFromOutsideSourceRootScriptRestorationTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @TempDir
    lateinit var tempDir: File

    @Test
    fun test(): Unit = runBlocking {
        val scriptFile = createScriptFileInTempDirectory()

        val ktFunction = readAction { scriptFile.findDescendantOfType<KtNamedFunction>() }
            ?: error("Cannot find function in ${scriptFile.text}")

        val pointer = readAction {
            analyze(ktFunction) {
                ktFunction.symbol.createPointer()
            }
        }

        val restoredName = readAction {
            analyze(ktFunction) {
                pointer.restoreSymbol()?.name
            }
        }
        assertNotNull(restoredName)
        assertEquals("foo", restoredName?.asString())
    }

    private suspend fun createScriptFileInTempDirectory(): KtFile {
        val tmpFile = tempDir.canonicalFile.resolve("script.kts")
            .apply {
                createNewFile()
                writeText("fun foo() = 42")
            }
        val virtualFile = StandardFileSystems.local().refreshAndFindFileByPath(tmpFile.absolutePath)!!
        val scriptFile = readAction { PsiManager.getInstance(myFixture.project).findFile(virtualFile) as KtFile }
        return scriptFile
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}

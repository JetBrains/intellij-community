// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.index

import com.intellij.openapi.application.runReadAction
import com.intellij.java.util.indexing.StubIndexPerFileElementTypeModificationTrackerTestHelper
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class KotlinPerFileElementTypeModificationTrackerTest {

    companion object {
        val KOTLIN get() = KtNodeTypes.FILE

        private val projectFixture = kotlinProjectFixture()
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    private val helper = StubIndexPerFileElementTypeModificationTrackerTestHelper()

    @BeforeEach
    fun setUp() {
        helper.setUp()
    }

    @Test
    fun `test mod counter changes on file creation and stub change`() {
        runReadAction { helper.initModCounts(KOTLIN) }
        val psi = myFixture.addFileToProject("a/Foo.kt", """
            class Foo { 
              var value: Integer = 42
            }
        """.trimIndent())
        runReadAction { helper.ensureStubIndexUpToDate(myFixture.project) }
        runReadAction { helper.checkModCountHasChanged(KOTLIN) }
        WriteAction.run<Throwable> { VfsUtil.saveText(psi.containingFile.virtualFile, """
            class Foo {
              var value: Double = 42.42
            }
        """.trimIndent()); }
        runReadAction { helper.checkModCountHasChanged(KOTLIN) }
    }

    @Test
    fun `test mod counter doesnt change on non-stub changes`() {
        runReadAction { helper.initModCounts(KOTLIN) }
        val psi = myFixture.addFileToProject("Foo.kt", """
            class Foo { 
              fun test(x: Integer): Boolean {
                return false
              }
            }
        """.trimIndent())
        runReadAction { helper.checkModCountHasChanged(KOTLIN) }
        runReadAction { helper.ensureStubIndexUpToDate(myFixture.project) }

        WriteAction.run<Throwable> { VfsUtil.saveText(psi.containingFile.virtualFile, """
            class Foo {
              fun test(x: Integer): Boolean {
                return x >= 0
              }
            }
        """.trimIndent()); }
        runReadAction { helper.checkModCountIsSame(KOTLIN) }
    }
}

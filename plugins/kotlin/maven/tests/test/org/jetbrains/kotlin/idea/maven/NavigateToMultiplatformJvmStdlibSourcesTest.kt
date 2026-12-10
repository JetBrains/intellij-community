// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.maven

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiElement
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.idea.maven.project.MavenProjectsManager
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.projectStructure.kaModule
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.test.KotlinJdkAndSeparatedMultiplatformJvmStdlibDescriptor
import org.jetbrains.kotlin.idea.test.invalidateLibraryCache
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class NavigateToMultipartJvmStdlibSourcesTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    @BeforeEach
    fun setUp() {
        invalidateLibraryCache(myFixture.project)
    }

    // See KTIJ-23874
    @OptIn(KaExperimentalApi::class)
    @Test
    fun testNavigateToCorrectStdlibSourcesInMavenProject(): Unit = timeoutRunBlocking {
        MavenProjectsManager.getInstance(myFixture.project).initForTests()
        val stdlibCommonElement = configureAndResolve("""
            fun foo() {
                mapOf("" to "").<caret>mapNotNull {  }
            }
        """.trimIndent())!!
        assertEquals("Library sources of kotlin-stdlib", readAction { stdlibCommonElement.kaModule(null).moduleDescription })

        val stdlibJvmElement = configureAndResolve("""
            fun bar() {
                <caret>sortedMapOf(1 to 2)
            }
        """.trimIndent())!!
        assertEquals("Library sources of kotlin-stdlib", readAction { stdlibJvmElement.kaModule(null).moduleDescription })
    }

    private suspend fun configureAndResolve(text: String): PsiElement? {
        withContext(Dispatchers.EDT) {
            myFixture.configureByText(KotlinFileType.INSTANCE, text)
        }
        return readAction {
            val ref = myFixture.file.findReferenceAt(myFixture.caretOffset)
            ref?.resolve()?.navigationElement
        }
    }

    private companion object {
        private val projectFixture = lightJavaProjectFixture(KotlinJdkAndSeparatedMultiplatformJvmStdlibDescriptor.TWO_PART_STDLIB_WITH_SOURCES)
    }
}

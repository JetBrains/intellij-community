// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.search

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.AnnotatedMembersSearch
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.test.KotlinJdkAndLibraryProjectDescriptor
import org.jetbrains.kotlin.idea.test.TestMetadataUtil
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.search.checkClassWithDirectives
import org.jetbrains.kotlin.search.checkSearchResult
import org.jetbrains.kotlin.search.findPsiClass
import org.jetbrains.kotlin.test.InTextDirectivesUtils
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.kotlin.utils.PathUtil.getResourcePathForClass
import org.junit.Assert
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.io.File

@TestApplication
@TestRoot("idea/tests")
@TestMetadata("testData/search/junit")
class JUnitMembersSearcherTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private lateinit var fileName: String

    @BeforeEach
    fun setUpFileName(testInfo: TestInfo) {
        fileName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false) + ".kt"
    }

    @Test
    fun testJunit3() {
        doJUnit3test()
    }

    @Test
    fun testJunit4() {
        doJUnit4test()
    }

    @Test
    fun testJunit4Alias() {
        doJUnit4test()
    }

    @Test
    fun testJunit4FancyAlias() {
        doJUnit4test()
    }

    private fun doJUnit3test() {
        checkClassWithDirectives(myFixture, javaClass, fileName)
    }

    private fun doJUnit4test() {
        val testDataFile = File(TestMetadataUtil.getTestDataPath(javaClass), fileName)
        myFixture.configureByFile(fileName)
        val directives = InTextDirectivesUtils.findListWithPrefixes(FileUtil.loadFile(testDataFile, true), "// ANNOTATION: ")
        assertFalse(directives.isEmpty(), "Specify ANNOTATION directive in test file")
        val annotationClassName = directives[0]
        val project = myFixture.project
        val psiClass = runReadAction { findPsiClass(project, annotationClassName) }
        checkSearchResult(testDataFile, AnnotatedMembersSearch.search(psiClass, GlobalSearchScope.projectScope(project)))
    }

    companion object {
        private val DESCRIPTOR = KotlinJdkAndLibraryProjectDescriptor(getResourcePathForClass(Assert::class.java).toPath())
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

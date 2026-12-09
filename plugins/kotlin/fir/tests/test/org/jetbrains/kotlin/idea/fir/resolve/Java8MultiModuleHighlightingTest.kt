// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.resolve

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.addModuleDependency
import org.jetbrains.kotlin.idea.test.allKotlinFiles
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class Java8MultiModuleHighlightingTest {
    private val fixture by kotlinMultiModuleTestFixture(projectFixture, IDEA_TEST_DATA_DIR.resolve("multiModuleHighlighting").slashedPath)

    @Test
    fun testDifferentJdk() {
        val module1 = fixture.module("jdk8") { IdeaTestUtil.getMockJdk18() }
        val module2 = fixture.module("jdk6") { IdeaTestUtil.getMockJdk16() }

        module1.addModuleDependency(module2)

        val files = runReadAction { fixture.project.allKotlinFiles() }
        for (file in files) {
            fixture.configureByExistingFile(file.virtualFile!!)
            fixture.doDoTest(true, false)
        }
        assertTrue(files.isNotEmpty())
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}

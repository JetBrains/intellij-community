// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.navigation

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.LightJavaProject
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.TestFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class NavigateToStdlibSourceRegressionTest : NavigateToLibraryRegressionTest() {

    @Test
    fun testRefToAssertEquals() {
        val navigationElement = configureAndResolve("import kotlin.io.createTempDir; val x = <caret>createTempDir()")
        runReadAction {
            assertEquals("Utils.kt", navigationElement.containingFile.name)
        }
    }

    override fun projectFixture(): TestFixture<LightJavaProject> = stdlibSourcesProjectFixture

    companion object {
        private val stdlibSourcesProjectFixture =
            lightJavaProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}

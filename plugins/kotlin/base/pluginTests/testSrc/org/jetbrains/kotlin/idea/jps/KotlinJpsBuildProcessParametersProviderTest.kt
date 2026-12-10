// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.jps

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinJpsPluginSettingsTestUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.Test

@TestApplication
class KotlinJpsBuildProcessParametersProviderTest {
    companion object {
        private val projectFixture = projectFixture()
    }

    private val project: Project get() = projectFixture.get()

    @TestDisposable
    lateinit var testRootDisposable: Disposable

    @Test
    fun `test an unsupported Kotlin version fails the classpath with the rejection message`() {
        assertProviderFailsWithRejectionMessage { classPath }
    }

    @Test
    fun `test an unsupported Kotlin version fails the path parameters with the rejection message`() {
        assertProviderFailsWithRejectionMessage { pathParameters }
    }

    private fun assertProviderFailsWithRejectionMessage(parameters: KotlinJpsBuildProcessParametersProvider.() -> Unit) {
        KotlinJpsPluginSettingsTestUtil.setBuildToolsApiEnabled(false, testRootDisposable)
        KotlinJpsPluginSettingsTestUtil.setProjectJpsVersion(project, "2.6.0", testRootDisposable)

        try {
            parameters(KotlinJpsBuildProcessParametersProvider(project))
            fail("Expected the provider to fail for Kotlin 2.6.0 with the Build Tools API off")
        } catch (e: IllegalStateException) {
            assertEquals(KotlinJpsPluginSettingsTestUtil.legacyCompilerRejectionMessage("2.6.0"), e.message)
        }
    }
}

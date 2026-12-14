// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle

import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.gradle.configuration.ResolveModulesPerSourceSetInMppBuildIssue
import org.jetbrains.plugins.gradle.service.project.open.setupGradleSettings
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger

@TestApplication
class ResolveModulesPerSourceSetInMppBuildIssueTest {
    companion object {
        private val projectFixture = projectFixture()
    }

    private val project by projectFixture

    @AfterEach
    fun tearDown() {
        GradleSettings.getInstance(project).apply {
            linkedProjectsSettings.forEach { projectSetting ->
                unlinkExternalProject(projectSetting.externalProjectPath)
            }
        }
    }

    @Test
    fun `test description contains QuickFix id`() {
        val buildIssue = ResolveModulesPerSourceSetInMppBuildIssue()
        assertTrue(
            buildIssue.quickFixes.single().id in buildIssue.description,
            "Expected link to the QuickFix in the build issues description"
        )
    }

    @Test
    fun `test quickFix updates GradleProjectSettings`() {
        val gradleSettings = GradleSettings.getInstance(project)
        gradleSettings.setupGradleSettings()
        gradleSettings.linkProject(GradleProjectSettings().apply {
            externalProjectPath = project.basePath
            isResolveModulePerSourceSet = false
        })

        assertFalse(
            gradleSettings.linkedProjectsSettings.single().isResolveModulePerSourceSet,
            "Expected isResolveModulePerSourceSet is false before running QuickFix"
        )

        val testProjectRefresher = TestProjectRefresher()
        timeoutRunBlocking {
            withContext(Dispatchers.EDT) {
                ResolveModulesPerSourceSetInMppBuildIssue(testProjectRefresher)
                    .quickFixes.single()
                    .runQuickFix(project, DataContext {})
            }
        }.get()

        assertTrue(
            gradleSettings.linkedProjectsSettings.single().isResolveModulePerSourceSet,
            "Expected isResolveModulePerSourceSet is true after running QuickFix"
        )

        assertEquals(
            1, testProjectRefresher.invocationCount.get(),
            "Expect single invocation of project refresher"
        )
    }
}

private class TestProjectRefresher : ResolveModulesPerSourceSetInMppBuildIssue.ProjectRefresher {
    val invocationCount = AtomicInteger(0)
    override fun invoke(project: Project): CompletableFuture<*> {
        invocationCount.getAndIncrement()
        return CompletableFuture.completedFuture(null)
    }
}

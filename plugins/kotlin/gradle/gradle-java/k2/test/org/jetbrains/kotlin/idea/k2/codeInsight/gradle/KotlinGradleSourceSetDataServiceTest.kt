// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.gradle

import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.idea.IJIgnore
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.gradle.facetSettings
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingVersionsSource
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.jetbrains.kotlin.idea.gradle.configuration.KotlinSourceSetData
import org.jetbrains.kotlin.idea.gradleJava.configuration.KotlinGradleProjectDataService
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedClass

@IJIgnore(issue = "KTIJ-38911")
@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@KotlinGradleImportingVersionsSource
class KotlinGradleSourceSetDataServiceTest(gradleVersion: String) {

    private val kotlinGradle by kotlinGradleImportingFixture(gradleVersion) { it.testDataDirName = "gradleSourceSetDataServiceTest" }
    private val importing get() = kotlinGradle.importing

    @Test
    @TargetVersions("7.6+")
    fun testSingleFacetPerModule() {
        kotlinGradle.configureByFiles()
        // This means a single module called project is imported rather than one per source set
        importing.currentExternalProjectSettings.isResolveModulePerSourceSet = false
        importing.importProject()
        assertDoesNotThrow {
            kotlinGradle.facetSettings("project")
        }
        assertThrows<AssertionError> {
            kotlinGradle.facetSettings("project.main")
        }
        assertThrows<AssertionError> {
            kotlinGradle.facetSettings("project.test")
        }
    }

    private val testSystemId = ProjectSystemId("TestSystem")

    // See KTIJ-27111 for details
    @Test
    @TargetVersions("7.6+")
    fun testExternalSystem() {
        kotlinGradle.configureByFiles()
        importing.currentExternalProjectSettings.isResolveModulePerSourceSet = false
        importing.importProject()
        assertDoesNotThrow {
            kotlinGradle.facetSettings("project")
        }

        val service = KotlinGradleProjectDataService()
        val currentSettings = importing.currentExternalProjectSettings
        // Fake external system projectData
        val projectData = ProjectData(testSystemId, "TestSystem", importing.project.projectFilePath!!, currentSettings.externalProjectPath)

        // Find the module nodes
        val gradleProjectData = ProjectDataManager.getInstance().getExternalProjectsData(importing.project, GradleConstants.SYSTEM_ID).first()
        val externalProjectData = gradleProjectData!!.externalProjectStructure!!
        val modulesNodes = ExternalSystemApiUtil.findAll(externalProjectData, ProjectKeys.MODULE)

        // main module
        val mainModule = modulesNodes.first()
        mainModule.clear(false)
        // Clear all the Gradle source sets, so that this module appears like from an external system,
        // but it has a Kotlin facet
        ExternalSystemApiUtil.getChildren(mainModule, KotlinSourceSetData.KEY).forEach {
            it.clear(true)
        }
        val modifiableProvider = ProjectDataManager.getInstance().createModifiableModelsProvider(importing.project)

        // We pretend that an external system has imported this project, including the existing Kotlin facet.
        // This call should NOT remove facets from other systems
        service.postProcess(modulesNodes, projectData, importing.project, modifiableProvider)
        runWriteActionAndWait {
            modifiableProvider.commit()
        }

        assertDoesNotThrow {
            kotlinGradle.facetSettings("project")
        }
    }
}
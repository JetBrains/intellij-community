// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.facets

import com.intellij.facet.FacetManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.module.Module
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.config.IKotlinFacetSettings
import org.jetbrains.kotlin.config.JvmTarget
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import org.jetbrains.kotlin.idea.facet.getOrCreateFacet
import org.jetbrains.kotlin.idea.facet.initializeIfNeeded
import org.jetbrains.kotlin.idea.project.ModulePlatformCache
import org.jetbrains.kotlin.idea.serialization.updateCompilerArguments
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.platform.TargetPlatform
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class ModulePlatformCacheTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture)
    private val project
        get() = fixture.project
    private val module
        get() = fixture.module
    val Module.targetPlatformFromCache: TargetPlatform
        get() = runReadAction { ModulePlatformCache.getInstance(project)[this] }
    val Module.targetPlatformFromFacet: TargetPlatform?
        get() = runReadAction { kotlinFacet.configuration.settings.targetPlatform }
    val Module.kotlinFacet: KotlinFacet
        get() = FacetManager.getInstance(this).allFacets.firstOrNull() as? KotlinFacet ?: error("Kotlin facet is not configured")

    @BeforeEach
    fun setUp() {
        ModulePlatformCache.getInstance(project) // initialize
        module.createFacetWithAdditionalSetup(JvmPlatforms.defaultJvmPlatform, false) {}
    }

    @AfterEach
    fun removeFacets() {
        val facetManager = FacetManager.getInstance(module)
        runWriteActionAndWait {
            val model = facetManager.createModifiableModel()
            facetManager.allFacets.forEach { model.removeFacet(it) }
            model.commit()
        }
    }

    @Test
    fun `test target platform cache invalidation on change of jvmTarget - default initial with non-null args`() {
        with(module.kotlinFacet) {
            configuration.settings.targetPlatform = JvmPlatforms.defaultJvmPlatform
            fireFacetChangedEvent(module, this)

            assertNotNull(configuration.settings.compilerArguments)

            updateCompilerArgumentsAndCheck("17")
            updateCompilerArgumentsAndCheck("1.8")
            updateCompilerArgumentsAndCheck("17")
        }
    }

    @Test
    fun `test target platform cache invalidation on change of jvmTarget - custom initial with non-null args and same first change`() {
        with(module.kotlinFacet) {
            configuration.settings.targetPlatform = JvmPlatforms.jvm17
            fireFacetChangedEvent(module, this)

            assertNotNull(configuration.settings.compilerArguments)

            updateCompilerArgumentsAndCheck("17")
            updateCompilerArgumentsAndCheck("1.8")
            updateCompilerArgumentsAndCheck("17")
        }
    }

    @Test
    fun `test target platform cache invalidation on change of jvmTarget - custom initial with non-null args and different first change`() {
        with(module.kotlinFacet) {
            configuration.settings.targetPlatform = JvmPlatforms.jvm11
            fireFacetChangedEvent(module, this)

            assertNotNull(configuration.settings.compilerArguments)

            updateCompilerArgumentsAndCheck("17")
            updateCompilerArgumentsAndCheck("1.8")
            updateCompilerArgumentsAndCheck("17")
        }
    }

    @Test
    fun `test target platform cache invalidation on change of jvmTarget - default initial with null args`() {
        with(module.kotlinFacet) {
            configuration.settings.targetPlatform = JvmPlatforms.defaultJvmPlatform
            configuration.settings.compilerArguments = null
            fireFacetChangedEvent(module, this)

            assertNull(configuration.settings.compilerArguments)

            configuration.settings.targetPlatform = JvmPlatforms.defaultJvmPlatform
            fireFacetChangedEvent(module, this)
            assertEquals(module.targetPlatformFromFacet.toString(), module.targetPlatformFromCache.toString())

            updateTargetPlatformAndCheck(JvmTarget.JVM_1_8)
            updateTargetPlatformAndCheck(JvmTarget.JVM_17)
            updateTargetPlatformAndCheck(JvmTarget.JVM_1_8)
        }
    }

    @Test
    fun `test target platform cache invalidation on change of jvmTarget - custom initial with null args`() {
        with(module.kotlinFacet) {
            configuration.settings.targetPlatform = JvmPlatforms.defaultJvmPlatform
            configuration.settings.compilerArguments = null
            fireFacetChangedEvent(module, this)

            assertNull(configuration.settings.compilerArguments)

            configuration.settings.targetPlatform = JvmPlatforms.defaultJvmPlatform
            fireFacetChangedEvent(module, this)
            assertEquals(module.targetPlatformFromFacet.toString(), module.targetPlatformFromCache.toString())

            updateTargetPlatformAndCheck(JvmTarget.JVM_17)
            updateTargetPlatformAndCheck(JvmTarget.JVM_1_8)
            updateTargetPlatformAndCheck(JvmTarget.JVM_17)
        }
    }

    private fun Module.createFacetWithAdditionalSetup(
        platformKind: TargetPlatform?,
        useProjectSettings: Boolean,
        additionalSetup: IKotlinFacetSettings.() -> Unit
    ) {
        runWriteActionAndWait {
            val modelsProvider = ProjectDataManager.getInstance().createModifiableModelsProvider(project)
            with(getOrCreateFacet(modelsProvider, useProjectSettings).configuration.settings) {
                initializeIfNeeded(
                    this@createFacetWithAdditionalSetup,
                    modelsProvider.getModifiableRootModel(this@createFacetWithAdditionalSetup),
                    platformKind
                )
                additionalSetup()
            }
            modelsProvider.commit()
        }
    }

    private fun KotlinFacet.updateCompilerArgumentsAndCheck(jvmTarget: String) {
        this.configuration.settings.updateCompilerArguments {
            (this as K2JVMCompilerArguments).jvmTarget = jvmTarget
        }
        fireFacetChangedEvent(module, this)
        assertEquals(module.targetPlatformFromFacet.toString(), module.targetPlatformFromCache.toString())
    }

    private fun KotlinFacet.updateTargetPlatformAndCheck(jvmTarget: JvmTarget) {
        configuration.settings.targetPlatform = JvmPlatforms.jvmPlatformByTargetVersion(jvmTarget)
        fireFacetChangedEvent(module, this)
        assertEquals(module.targetPlatformFromFacet.toString(), module.targetPlatformFromCache.toString())
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}

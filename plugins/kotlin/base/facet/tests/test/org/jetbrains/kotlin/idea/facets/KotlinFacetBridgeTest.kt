// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.facets

import com.intellij.facet.FacetManager
import com.intellij.facet.impl.ui.FacetEditorImpl
import com.intellij.facet.mock.MockFacetEditorContext
import com.intellij.facet.ui.FacetEditorContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.JavaModuleType
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.config.CompilerSettings
import org.jetbrains.kotlin.config.ExternalSystemTestRunTask
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import org.jetbrains.kotlin.idea.workspaceModel.KotlinSettingsEntity
import org.jetbrains.kotlin.idea.workspaceModel.deserializeExternalSystemTestRunTask
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinFacetBridgeTest {
    private val module by moduleFixture
    @Suppress("unused")
    private val facetFixture = kotlinFacetFixture(moduleFixture)
    private val project get() = module.project

    @Test
    fun testSimpleKotlinFacetCreate() {
        getKotlinFacet(module)
        checkStorageForEntityAndFacet()
    }

    @Test
    fun testEditorTabConfigurationOnFacetCreation() {
        val facet = getKotlinFacet(module)
        val editorContext: FacetEditorContext = MockFacetEditorContext(getKotlinFacet(module))
        timeoutRunBlocking(1.minutes) {
            withContext(Dispatchers.EDT) {
                var facetEditorTab: FacetEditorImpl? = null
                try {
                    facetEditorTab = FacetEditorImpl(editorContext, facet.configuration)
                    facetEditorTab.let {
                        it.getComponent()
                        it.reset()
                        assertNotNull(it.component)
                    }
                } finally {
                    facetEditorTab?.disposeUIResources()
                }
            }
        }
    }

    @Test
    fun testFacetRenameAndRemove() {
        val oldFacetName = "Kotlin"
        val newFacetName = "NewFacetName"
        val mainFacet = getKotlinFacet(module)
        checkStorageForEntityAndFacet()

        val facetManager = FacetManager.getInstance(module)
        var modifiableModel = facetManager.createModifiableModel()
        assertEquals(oldFacetName, modifiableModel.getFacetName(mainFacet))
        modifiableModel.rename(mainFacet, newFacetName)
        checkStorageForEntityAndFacet()
        assertEquals(oldFacetName, modifiableModel.getFacetName(mainFacet))
        assertEquals(newFacetName, modifiableModel.getNewName(mainFacet))

        runWriteActionAndWait {
            modifiableModel.commit()
        }

        assertEquals(newFacetName, mainFacet.name)
        checkStorageForEntityAndFacet(facetName = newFacetName)

        modifiableModel = facetManager.createModifiableModel()
        modifiableModel.removeFacet(mainFacet)
        runWriteActionAndWait {
            modifiableModel.commit()
        }

        val entityStorage = WorkspaceModel.getInstance(project).currentSnapshot
        assertEquals(emptyList<KotlinSettingsEntity>(), entityStorage.entities(KotlinSettingsEntity::class.java).toList())
        assertEquals(0, facetManager.allFacets.size)
    }

    @Test
    fun testCreateFacetWithDisabledUseProjectSettingsFlag() {
        val mainFacet = getKotlinFacet(module)
        checkStorageForEntityAndFacet()

        mainFacet.configuration.settings.useProjectSettings = false

        fireFacetChangedEvent(module, mainFacet)
        checkStorageForEntityAndFacet()
    }

    @Test
    fun testCreateFacetEnableHmpp() {
        val mainFacet = getKotlinFacet(module)
        checkStorageForEntityAndFacet()

        mainFacet.configuration.settings.isHmppEnabled = true

        fireFacetChangedEvent(module, mainFacet)
        checkStorageForEntityAndFacet()
    }

    @Test
    fun testCreateFacetExternalSystemProjectId() {
        val mainFacet = getKotlinFacet(module)
        checkStorageForEntityAndFacet()

        mainFacet.configuration.settings.externalSystemRunTasks =
            listOf(ExternalSystemTestRunTask("taskName", "externalSystemProjectId", "targetName", "kotlinPlatformId"))

        fireFacetChangedEvent(module, mainFacet)
        checkStorageForEntityAndFacet()
    }

    @Test
    fun testCreateFacetAndCheckNullableTypes() {
        val mainFacet = getKotlinFacet(module)
        checkStorageForEntityAndFacet()

        mainFacet.configuration.settings.compilerArguments = null
        mainFacet.configuration.settings.compilerSettings = null
        mainFacet.configuration.settings.targetPlatform = null
        mainFacet.configuration.settings.productionOutputPath = null
        mainFacet.configuration.settings.testOutputPath = null

        fireFacetChangedEvent(module, mainFacet)
        checkStorageForEntityAndFacet()
    }

    @Test
    fun testChangeCompilerSettingsAfterCreation() {
        val mainFacet = getKotlinFacet(module)
        checkStorageForEntityAndFacet()

        val additionalArgs = "foo"
        val scriptTemplates = "bar"
        // setup initial compiler settings
        mainFacet.configuration.settings.compilerSettings = CompilerSettings().apply {
            additionalArguments = additionalArgs
        }
        fireFacetChangedEvent(module, mainFacet)

        // change compiler settings after setup
        mainFacet.configuration.settings.compilerSettings?.scriptTemplates = scriptTemplates
        fireFacetChangedEvent(module, mainFacet)

        // check that both changes were applied
        assertTrue(getEntity().compilerSettings!!.additionalArguments == additionalArgs)
        assertTrue(getEntity().compilerSettings!!.scriptTemplates == scriptTemplates)
    }

    private fun getEntity(): KotlinSettingsEntity {
        val entityStorage = WorkspaceModel.getInstance(project).currentSnapshot
        val entities: List<KotlinSettingsEntity> = entityStorage.entities(KotlinSettingsEntity::class.java).toList()
        assertEquals(1, entities.size, entities.toString())
        return entities[0]
    }

    private fun checkStorageForEntityAndFacet(facetName: String = "Kotlin") {
        val entity = getEntity()
        assertEquals(facetName, entity.name)
        assertEquals(module.name, entity.module.name)

        val facetManager = FacetManager.getInstance(module)
        assertEquals(1, facetManager.allFacets.size)
        val facet = facetManager.allFacets[0] as KotlinFacet
        assertEquals(facetName, facet.name)

        assertTrue(
            entity.useProjectSettings == facet.configuration.settings.useProjectSettings,
            "Use project settings differs. Entity: ${entity.useProjectSettings}, facet: ${facet.configuration.settings.useProjectSettings}"
        )
        assertTrue(
            entity.isHmppEnabled == facet.configuration.settings.isHmppEnabled,
            "isHmppEnabled differs. Entity: ${entity.isHmppEnabled}, facet: ${facet.configuration.settings.isHmppEnabled}"
        )
        assertTrue(
            entity.externalSystemRunTasks.map { deserializeExternalSystemTestRunTask(it) } == facet.configuration.settings.externalSystemRunTasks,
            "externalSystemRunTasks differs. Entity: ${entity.externalSystemRunTasks}, facet: ${facet.configuration.settings.externalSystemRunTasks}"
        )
        assertTrue(
            entity.compilerArguments == null,
            "compilerArguments is not null"
        )
        assertTrue(
            entity.compilerSettings == null,
            "compilerSettings is not null"
        )
        assertTrue(
            entity.targetPlatform == null,
            "targetPlatform differs. Entity: ${entity.targetPlatform}, facet: ${facet.configuration.settings.targetPlatform}"
        )
        assertTrue(
            entity.productionOutputPath == facet.configuration.settings.productionOutputPath,
            "productionOutputPath differs. Entity: ${entity.productionOutputPath}, facet: ${facet.configuration.settings.productionOutputPath}"
        )
        assertTrue(
            entity.testOutputPath == facet.configuration.settings.testOutputPath,
            "testOutputPath differs. Entity: ${entity.testOutputPath}, facet: ${facet.configuration.settings.testOutputPath}"
        )
    }

    companion object {
        private val projectFixture = projectFixture()
        private val moduleFixture = projectFixture.moduleFixture(name = "kotlinFacetModule", moduleType = JavaModuleType.getModuleType().id)
    }
}

// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.facets

import com.intellij.facet.Facet
import com.intellij.facet.FacetManager
import com.intellij.facet.FacetManagerListener
import com.intellij.facet.impl.FacetUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.testFramework.createOrLoadProject
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.workspaceModel.ide.impl.jps.serialization.BaseIdeSerializationContext
import com.intellij.workspaceModel.ide.legacyBridge.WorkspaceFacetContributor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.config.KotlinFacetSettings
import org.jetbrains.kotlin.config.KotlinModuleKind
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import org.jetbrains.kotlin.idea.facet.KotlinFacetType
import org.jetbrains.kotlin.idea.workspaceModel.KotlinFacetBridgeFactory
import org.jetbrains.kotlin.idea.workspaceModel.KotlinFacetContributor
import org.jetbrains.kotlin.idea.workspaceModel.KotlinModuleSettingsSerializer
import org.jetbrains.kotlin.idea.workspaceModel.KotlinSettingsEntity
import org.jetbrains.kotlin.idea.workspaceModel.kotlinSettings
import org.jetbrains.kotlin.idea.workspaceModel.modifyKotlinSettingsEntity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class KotlinFacetEventListenerTest {
    private val tempDir by tempPathFixture()

    @BeforeEach
    fun setUp() {
        assumeTrue(KotlinFacetBridgeFactory.kotlinFacetBridgeEnabled, "Execute only if kotlin facet bridge enabled")
        assertTrue(!WorkspaceFacetContributor.EP_NAME.extensions.none { (it as Any) is KotlinFacetContributor },
                   "KotlinFacetContributor is not registered")
        assertTrue(!BaseIdeSerializationContext.CUSTOM_FACET_RELATED_ENTITY_SERIALIZER_EP.extensions.none { (it as Any) is KotlinModuleSettingsSerializer },
                   "KotlinModuleSettingsSerializer is not registered")
    }

    @Test
    fun compareFacetEventsWithNewImplementation() {
        val eventFromOldImplementation = executeWithKotlinFacetBridge(false) {
            return@executeWithKotlinFacetBridge basicScenarioWithFacetEvents("legacy")
        }
        val eventFromNewImplementation = executeWithKotlinFacetBridge(true) {
            return@executeWithKotlinFacetBridge basicScenarioWithFacetEvents("workspaceModel")
        }
        assertEquals(eventFromOldImplementation, eventFromNewImplementation)
    }

    @Test
    fun checkFacetUpdateUseProjectSettingsViaWorkspaceModelModification() {
        val eventFromNewImplementation = executeWithKotlinFacetBridge(true) {
            return@executeWithKotlinFacetBridge facetUpdateUseProjectSettingsViaEntities()
        }
        assertEquals(
            """
        before added[Kotlin]
        added[Kotlin]
        changed[Kotlin]
        before removed[Kotlin]
        removed[Kotlin]
        
      """.trimIndent(), eventFromNewImplementation
        )
    }

    @Test
    fun checkFacetRenameViaWorkspaceModelModification() {
        val eventFromNewImplementation = executeWithKotlinFacetBridge(true) {
            return@executeWithKotlinFacetBridge facetRenameViaEntities()
        }
        assertEquals(
            """
        before added[Kotlin]
        added[Kotlin]
        before renamed[Kotlin]
        renamed[New Name]
        before removed[New Name]
        removed[New Name]
        
      """.trimIndent(), eventFromNewImplementation
        )
    }

    private fun facetRenameViaEntities(): String = runBlocking {
        val listener = MyFacetManagerListener()
        createOrLoadProject(tempDir, useDefaultProjectSettings = false) { project ->
            withContext(Dispatchers.EDT) {
                runWriteActionAndWait {
                    project.messageBus.connect().subscribe(FacetManager.FACETS_TOPIC, listener)
                    val moduleManager = ModuleManager.getInstance(project)

                    val modifiableModel = moduleManager.getModifiableModel()
                    modifiableModel.newModule("independent/independent.iml", "myModuleType")
                    modifiableModel.commit()

                    val workspaceModel = WorkspaceModel.getInstance(project)
                    val moduleEntity = workspaceModel.currentSnapshot.entities(ModuleEntity::class.java).first()
                    workspaceModel.updateProjectModel("add kotlin setting entity") {
                        it.modifyModuleEntity(moduleEntity) {
                            this.moduleSettings += createEmptyEntity()
                        }
                    }

                    val module = moduleManager.modules[0]
                    val facetManager = FacetManager.getInstance(module)
                    assertEquals(1, facetManager.allFacets.size)
                    val kotlinFacet = facetManager.allFacets[0] as KotlinFacet
                    assertEquals("Kotlin", kotlinFacet.name)

                    workspaceModel.updateProjectModel("rename") {
                        val kotlinSettingsEntity = it.entities(KotlinSettingsEntity::class.java).first()
                        it.modifyKotlinSettingsEntity(kotlinSettingsEntity) {
                            name = "New Name"
                        }
                    }
                    assertEquals(1, facetManager.allFacets.size)
                    val sameKotlinFacet = facetManager.allFacets[0] as KotlinFacet
                    assertSame(kotlinFacet, sameKotlinFacet)
                    assertEquals("New Name", sameKotlinFacet.name)

                    workspaceModel.updateProjectModel("remove") {
                        val kotlinSettingsEntity = it.entities(KotlinSettingsEntity::class.java).first()
                        it.removeEntity(kotlinSettingsEntity)
                    }
                    assertEquals(0, facetManager.allFacets.size)
                    assertTrue(kotlinFacet.isDisposed)
                    assertTrue(sameKotlinFacet.isDisposed)
                }
            }
        }
        return@runBlocking listener.events
    }

    private fun facetUpdateUseProjectSettingsViaEntities(): String = runBlocking {
        val listener = MyFacetManagerListener()
        createOrLoadProject(tempDir, useDefaultProjectSettings = false) { project ->
            withContext(Dispatchers.EDT) {
                runWriteActionAndWait {
                    project.messageBus.connect().subscribe(FacetManager.FACETS_TOPIC, listener)
                    val moduleManager = ModuleManager.getInstance(project)

                    val modifiableModel = moduleManager.getModifiableModel()
                    modifiableModel.newModule("independent/independent.iml", "myModuleType")
                    modifiableModel.commit()

                    val workspaceModel = WorkspaceModel.getInstance(project)
                    val moduleEntity = workspaceModel.currentSnapshot.entities(ModuleEntity::class.java).first()
                    workspaceModel.updateProjectModel("add Kotlin setting entity") {
                        it.modifyModuleEntity(moduleEntity) {
                            this.moduleSettings += createEmptyEntity()
                        }
                    }

                    val module = moduleManager.modules[0]
                    val facetManager = FacetManager.getInstance(module)
                    assertEquals(1, facetManager.allFacets.size)
                    val kotlinFacet = facetManager.allFacets[0] as KotlinFacet
                    assertEquals("Kotlin", kotlinFacet.name)

                    workspaceModel.updateProjectModel("Don't use project settings") {
                        val kotlinSettingsEntity = it.entities(KotlinSettingsEntity::class.java).first()
                        it.modifyKotlinSettingsEntity(kotlinSettingsEntity) {
                            useProjectSettings = false
                        }
                    }
                    assertEquals(1, facetManager.allFacets.size)
                    var sameKotlinFacet = facetManager.allFacets[0] as KotlinFacet
                    assertSame(kotlinFacet, sameKotlinFacet)

                    assertEquals(1, facetManager.allFacets.size)
                    sameKotlinFacet = facetManager.allFacets[0] as KotlinFacet
                    assertSame(kotlinFacet, sameKotlinFacet)

                    workspaceModel.updateProjectModel("remove") {
                        val kotlinSettingsEntity = it.entities(KotlinSettingsEntity::class.java).first()
                        it.removeEntity(kotlinSettingsEntity)
                    }
                    assertEquals(0, facetManager.allFacets.size)
                    assertTrue(kotlinFacet.isDisposed)
                    assertTrue(sameKotlinFacet.isDisposed)
                }
            }
        }
        return@runBlocking listener.events
    }

    private fun executeWithKotlinFacetBridge(facetBridgeEnabled: Boolean, action: () -> Any): Any {
        val registryValue = Registry.get("workspace.model.kotlin.facet.bridge")
        val initValue = registryValue.asBoolean()
        try {
            registryValue.setValue(facetBridgeEnabled)
            return action()
        } finally {
            registryValue.setValue(initValue)
        }
    }

    private fun basicScenarioWithFacetEvents(implementation: String): String = runBlocking {
        val listener = MyFacetManagerListener()
        createOrLoadProject(tempDir, useDefaultProjectSettings = false) { project ->
            withContext(Dispatchers.EDT) {
                runWriteActionAndWait {
                    project.messageBus.connect().subscribe(FacetManager.FACETS_TOPIC, listener)
                    val moduleManager = ModuleManager.getInstance(project)

                    val modifiableModuleModel = moduleManager.getModifiableModel()
                    modifiableModuleModel.newModule(implementation + "independent/independent.iml", "myModuleType")
                    modifiableModuleModel.commit()
                    FacetUtil.addFacet(moduleManager.modules[0], KotlinFacetType.INSTANCE)

                    val module = moduleManager.modules[0]
                    val facetManager = FacetManager.getInstance(module)
                    val facets = facetManager.allFacets
                    assertTrue(facets.isNotEmpty(), "facets must not be empty")
                    val kotlinFacet = facets[0] as KotlinFacet

                    var modifiableModel = facetManager.createModifiableModel()
                    modifiableModel.rename(kotlinFacet, "New_Name")
                    modifiableModel.commit()

                    modifiableModel = facetManager.createModifiableModel()
                    modifiableModel.removeFacet(kotlinFacet)
                    modifiableModel.commit()
                }
            }
        }
        return@runBlocking listener.events
    }

    private fun createEmptyEntity() =
        KotlinSettingsEntity(name = KotlinFacetType.INSTANCE.presentableName,
                             moduleId = ModuleId(""),
                             sourceRoots = emptyList(),
                             configFileItems = emptyList(),
                             useProjectSettings = true,
                             implementedModuleNames = emptyList(),
                             dependsOnModuleNames = emptyList(),
                             additionalVisibleModuleNames = emptySet(),
                             sourceSetNames = emptyList(),
                             isTestModule = false,
                             externalProjectId = "",
                             isHmppEnabled = false,
                             pureKotlinSourceFolders = emptyList(),
                             kind = KotlinModuleKind.DEFAULT,
                             externalSystemRunTasks = emptyList(),
                             version = KotlinFacetSettings.CURRENT_VERSION,
                             flushNeeded = false,
                             entitySource = object : EntitySource {})

    private class MyFacetManagerListener : FacetManagerListener {
        private val myEvents = StringBuilder()
        override fun beforeFacetAdded(facet: Facet<*>) {
            myEvents.append("before added[").append(facet.name).append("]\n")
        }

        override fun beforeFacetRemoved(facet: Facet<*>) {
            myEvents.append("before removed[").append(facet.name).append("]\n")
        }

        override fun beforeFacetRenamed(facet: Facet<*>) {
            myEvents.append("before renamed[").append(facet.name).append("]\n")
        }

        override fun facetRenamed(facet: Facet<*>, oldName: String) {
            myEvents.append("renamed[").append(facet.name).append("]\n")
        }

        override fun facetConfigurationChanged(facet: Facet<*>) {
            myEvents.append("changed[").append(facet.name).append("]\n")
        }

        override fun facetAdded(facet: Facet<*>) {
            myEvents.append("added[").append(facet.name).append("]\n")
        }

        override fun facetRemoved(facet: Facet<*>) {
            myEvents.append("removed[").append(facet.name).append("]\n")
        }

        val events: String
            get() {
                val eventsAsString = myEvents.toString()
                myEvents.setLength(0)
                return eventsAsString
            }
    }
}
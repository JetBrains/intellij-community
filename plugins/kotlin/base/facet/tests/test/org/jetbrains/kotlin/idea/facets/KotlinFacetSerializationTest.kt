// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.facets

import com.intellij.facet.FacetManager
import com.intellij.facet.impl.FacetUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.Module
import com.intellij.openapi.util.registry.Registry
import com.intellij.project.stateStore
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.config.CompilerSettings
import org.jetbrains.kotlin.config.KotlinModuleKind
import org.jetbrains.kotlin.config.LanguageVersion
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import org.jetbrains.kotlin.idea.facet.KotlinFacetType
import org.jetbrains.kotlin.idea.workspaceModel.KotlinFacetBridgeFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinFacetSerializationTest {
    /**
     * Each test gets a new project, as the JUnit 4 `ProjectRule` gave it.
     * Each test saves the module file, and [verifyImlDoesntExist] checks that the module file does not exist before the test.
     */
    private val project by projectFixture()

    private lateinit var module: Module

    @BeforeEach
    fun verifyImlDoesntExist() {
        assumeTrue(KotlinFacetBridgeFactory.kotlinFacetBridgeEnabled, "Execute only if kotlin facet bridge enabled")
        timeoutRunBlocking(1.minutes) {
            withContext(Dispatchers.EDT) {
                LightProjectDescriptor().setUpProject(project, object : LightProjectDescriptor.SetupHandler {
                    override fun moduleCreated(module: Module) {
                        this@KotlinFacetSerializationTest.module = module
                    }
                })
            }
        }
        assertFalse(Files.exists(module.moduleNioFile))
    }

    @Test
    fun `test simple kotlin settings serialization old implementation`() = runBlocking {
        executeWithKotlinFacetBridgeAsync(false) {
            checkSimpleKotlinSettingsSerialization()
        }
    }

    @Test
    fun `test simple kotlin settings serialization new implementation`() = runBlocking {
        executeWithKotlinFacetBridgeAsync(true) {
            checkSimpleKotlinSettingsSerialization()
        }
    }

    @Test
    fun `test complex kotlin settings serialization old implementation`() = runBlocking {
        executeWithKotlinFacetBridgeAsync(false) {
            checkComplexKotlinSettingsSerialization()
        }
    }

    @Test
    fun `test complex kotlin settings serialization new implementation`() = runBlocking {
        assumeTrue(KotlinFacetBridgeFactory.kotlinFacetBridgeEnabled, "Execute only if kotlin facet bridge enabled")
        executeWithKotlinFacetBridgeAsync(true) {
            checkComplexKotlinSettingsSerialization()
        }
    }

    private suspend fun checkComplexKotlinSettingsSerialization() {
        withContext(Dispatchers.EDT) {
            val mainFacet = FacetUtil.addFacet(module, KotlinFacetType.INSTANCE)

            with(mainFacet.configuration.settings) {
                useProjectSettings = false
                isHmppEnabled = true
                kind = KotlinModuleKind.COMPILATION_AND_SOURCE_SET_HOLDER
                compilerArguments = K2JVMCompilerArguments()
                apiLevel = LanguageVersion.KOTLIN_1_0
                languageLevel = LanguageVersion.KOTLIN_1_3
                implementedModuleNames = listOf("implementedModule1", "implementedModule2")
                dependsOnModuleNames = listOf("dependsOnModule1", "dependsOnModule2")
                additionalVisibleModuleNames = setOf("friend1", "friend2")
                compilerSettings = CompilerSettings().apply {
                    additionalArguments = "foo"
                }
                compilerSettings!!.scriptTemplates = "boo"
            }


            fireFacetChanged(mainFacet)

        }
        project.stateStore.save()

        val content: String = Files.readString(module.moduleNioFile).replace("\r\n", "\n")
        assertEquals(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <module type="EMPTY_MODULE" version="4">
              <component name="FacetManager">
                <facet type="kotlin-language" name="Kotlin">
                  <configuration version="5" useProjectSettings="false" isTestModule="false" isHmppProject="true">
                    <implements>
                      <implement>implementedModule1</implement>
                      <implement>implementedModule2</implement>
                    </implements>
                    <dependsOnModuleNames>
                      <dependsOn>dependsOnModule1</dependsOn>
                      <dependsOn>dependsOnModule2</dependsOn>
                    </dependsOnModuleNames>
                    <additionalVisibleModuleNames>
                      <friend>friend1</friend>
                      <friend>friend2</friend>
                    </additionalVisibleModuleNames>
                    <newMppModelJpsModuleKind>COMPILATION_AND_SOURCE_SET_HOLDER</newMppModelJpsModuleKind>
                    <compilerSettings>
                      <option name="additionalArguments" value="foo" />
                      <option name="scriptTemplates" value="boo" />
                    </compilerSettings>
                    <compilerArguments>
                      <stringArguments>
                        <stringArg name="apiVersion" arg="1.0" />
                        <stringArg name="languageVersion" arg="1.3" />
                      </stringArguments>
                    </compilerArguments>
                  </configuration>
                </facet>
              </component>
              <component name="NewModuleRootManager" inherit-compiler-output="true">
                <exclude-output />
                <content url="temp:///src">
                  <sourceFolder url="temp:///src" isTestSource="false" />
                </content>
                <orderEntry type="sourceFolder" forTests="false" />
              </component>
            </module>
            """.trimIndent(), content
        )

        withContext(Dispatchers.EDT) {
            runWriteActionAndWait {
                val facetManager = FacetManager.getInstance(module)
                val model = facetManager.createModifiableModel()
                model.removeFacet(facetManager.allFacets[0])
                model.commit()
            }
        }
    }


    private suspend fun executeWithKotlinFacetBridgeAsync(facetBridgeEnabled: Boolean, action: suspend () -> Unit) {
        val registryValue = Registry.get("workspace.model.kotlin.facet.bridge")
        val initValue = registryValue.asBoolean()
        try {
            registryValue.setValue(facetBridgeEnabled)
            return action()
        } finally {
            registryValue.setValue(initValue)
        }
    }

    private suspend fun checkSimpleKotlinSettingsSerialization() {
        withContext(Dispatchers.EDT) {
            FacetUtil.addFacet(module, KotlinFacetType.INSTANCE)
        }
        project.stateStore.save()

        assertTrue(Files.exists(module.moduleNioFile))
        val content: String = Files.readString(module.moduleNioFile).replace("\r\n", "\n")
        assertEquals(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <module type="EMPTY_MODULE" version="4">
              <component name="FacetManager">
                <facet type="kotlin-language" name="Kotlin">
                  <configuration version="5" />
                </facet>
              </component>
              <component name="NewModuleRootManager" inherit-compiler-output="true">
                <exclude-output />
                <content url="temp:///src">
                  <sourceFolder url="temp:///src" isTestSource="false" />
                </content>
                <orderEntry type="sourceFolder" forTests="false" />
              </component>
            </module>
            """.trimIndent(), content
        )

        withContext(Dispatchers.EDT) {
            runWriteActionAndWait {
                val facetManager = FacetManager.getInstance(module)
                val model = facetManager.createModifiableModel()
                model.removeFacet(facetManager.allFacets[0])
                model.commit()
            }
        }
    }

    private fun fireFacetChanged(facet: KotlinFacet) {
        val module: Module = facet.module
        if (!module.isDisposed && !module.project.isDisposed) {
            FacetManager.getInstance(module).facetConfigurationChanged(facet)
        }
    }
}
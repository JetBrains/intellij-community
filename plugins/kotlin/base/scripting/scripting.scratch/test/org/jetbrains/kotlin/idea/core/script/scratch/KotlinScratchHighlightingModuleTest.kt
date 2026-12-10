// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.scratch

import com.intellij.ide.scratch.ScratchFileService
import com.intellij.ide.scratch.ScratchRootType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.module.Module
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.core.script.modules.KotlinScriptEntityProvider
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinScratchHighlightingModuleTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val project get() = fixture.project
    private val module get() = fixture.module

    private val testScope = CoroutineScope(SupervisorJob())
    private lateinit var testName: String

    @BeforeEach
    fun rememberTestName(testInfo: TestInfo) {
        testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false)
    }

    @AfterEach
    fun cancelScope() {
        testScope.cancel()
    }

    @Test
    fun testSymbolFromSelectedModuleResolves() {
        fixture.addFileToProject("Alpha.kt", "class Alpha")
        val scratch = createScratch("Alpha()")

        scratch.bindTo(module)

        val entity = requireNotNull(KotlinScriptEntityProvider.findKotlinScriptEntity(project, scratch.virtualFile))
        assertEquals(listOf(ModuleId(module.name)), entity.relatedModuleIds)
        scratch.checkMetaInfoHighlighting("alphaWithModuleSelected.kts.highlighting")
    }

    @Test
    fun testSymbolIsUnresolvedWhenNoModuleSelected() {
        fixture.addFileToProject("Alpha.kt", "class Alpha")
        val scratch = createScratch("Alpha()")

        scratch.bindTo(null)

        scratch.checkMetaInfoHighlighting("alphaWithoutModuleSelected.kts.highlighting", allowErrors = true)
    }

    private fun KotlinScratchFile.bindTo(boundModule: Module?) {
        setModule(boundModule)
        awaitConfigurationReloads(testScope)
        assertScriptEntity()
    }

    private fun createScratch(text: String): KotlinScratchFile {
        val name = "$testName.kts"
        val scratch = timeoutRunBlocking(1.minutes) {
            withContext(Dispatchers.EDT) {
                ScratchRootType.getInstance().createScratchFile(
                    project, name, KotlinLanguage.INSTANCE, text, ScratchFileService.Option.create_if_missing
                )
            }
        } ?: error("Couldn't create scratch file")

        IndexingTestUtil.waitUntilIndexesAreReady(project)
        return KotlinScratchFile(project, scratch, testScope)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

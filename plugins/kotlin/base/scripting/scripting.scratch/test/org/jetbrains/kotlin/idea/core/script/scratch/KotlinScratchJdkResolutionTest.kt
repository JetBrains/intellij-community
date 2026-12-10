// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.scratch

import com.intellij.ide.scratch.ScratchFileService
import com.intellij.ide.scratch.ScratchRootType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.runAll
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.lang.JavaVersion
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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinScratchJdkResolutionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val project get() = fixture.project
    private val module get() = fixture.module

    private val testScope = CoroutineScope(SupervisorJob())
    private lateinit var testName: String

    private var registeredJdk: Sdk? = null
    private var originalProjectSdk: Sdk? = null
    private var projectSdkChanged = false

    @BeforeEach
    fun rememberTestName(testInfo: TestInfo) {
        testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false)
    }

    @AfterEach
    fun tearDown() {
        runAll(
            { restoreProjectSdk() },
            { unregisterMockJdk() },
            { testScope.cancel() },
        )
    }

    @Test
    fun testSelectedJdkReachesScriptEntity() {
        val jdk = resolvableJdk()
        val scratch = createScratch("println(\"hello\")")
        assertNull(scratch.module, "jdkSupplier prefers the module SDK, so this test needs no module bound")

        scratch.selectJdkAndWait(jdk)

        val entity = KotlinScriptEntityProvider.provide(project, scratch.virtualFile)
        assertEquals(jdk.name, entity?.sdkId?.name, "the selected JDK must reach the script entity")
    }

    @Test
    fun testJdkGatedApiResolvesOnlyUnderModernJdk() {
        val modernJdk = resolvableJdk()
        assertTrue(isAtLeast17(modernJdk), "fixture JDK must be 17+ for java.util.HexFormat to exist")
        val legacyJdk = registerMockJdk()

        val scratch = createScratch(HEX_FORMAT_SCRIPT)

        scratch.selectJdkAndWait(modernJdk)
        scratch.checkMetaInfoHighlighting("hexFormatUnderModernJdk.kts.highlighting")

        scratch.selectJdkAndWait(legacyJdk)
        scratch.checkMetaInfoHighlighting("hexFormatUnderLegacyJdk.kts.highlighting", allowErrors = true)
    }

    @Test
    fun testScratchJdkOverridesProjectJdk() {
        val projectJdk = resolvableJdk()
        assertTrue(isAtLeast17(projectJdk), "project JDK must be 17+ for this test to mean anything")
        setProjectSdk(projectJdk)
        val legacyJdk = registerMockJdk()

        val scratch = createScratch(HEX_FORMAT_SCRIPT)

        scratch.selectJdkAndWait(legacyJdk)

        scratch.checkMetaInfoHighlighting("hexFormatUnderLegacyJdkWithModernProjectJdk.kts.highlighting", allowErrors = true)
    }

    private fun KotlinScratchFile.selectJdkAndWait(jdk: Sdk) {
        selectJdk(jdk)
        awaitConfigurationReloads(testScope)
        assertEquals(
            jdk.name,
            KotlinScriptEntityProvider.provide(project, virtualFile)?.sdkId?.name,
            "the selected JDK '${jdk.name}' never reached KotlinScriptEntity.sdkId",
        )
    }

    private fun createScratch(text: String): KotlinScratchFile {
        val scratch = timeoutRunBlocking(1.minutes) {
            withContext(Dispatchers.EDT) {
                ScratchRootType.getInstance().createScratchFile(
                    project, "$testName.kts", KotlinLanguage.INSTANCE, text,
                    ScratchFileService.Option.create_if_missing
                )
            }
        } ?: error("Couldn't create scratch file")

        IndexingTestUtil.waitUntilIndexesAreReady(project)
        return KotlinScratchFile(project, scratch, testScope)
    }

    private fun resolvableJdk(): Sdk {
        val jdk = checkNotNull(ModuleRootManager.getInstance(module).sdk) { "fixture must expose a module SDK" }
        checkNotNull(ProjectJdkTable.getInstance().findJdk(jdk.name)) {
            "fixture SDK must be registered in ProjectJdkTable for sdkId to resolve"
        }
        return jdk
    }

    private fun registerMockJdk(): Sdk {
        val jdk = IdeaTestUtil.getMockJdk18()
        runWriteActionAndWait { ProjectJdkTable.getInstance().addJdk(jdk) }
        registeredJdk = jdk
        return jdk
    }

    private fun unregisterMockJdk() {
        val jdk = registeredJdk ?: return
        registeredJdk = null
        runWriteActionAndWait { ProjectJdkTable.getInstance().removeJdk(jdk) }
    }

    private fun setProjectSdk(jdk: Sdk) {
        val rootManager = ProjectRootManager.getInstance(project)
        originalProjectSdk = rootManager.projectSdk
        projectSdkChanged = true
        runWriteActionAndWait { rootManager.projectSdk = jdk }
    }

    private fun restoreProjectSdk() {
        if (!projectSdkChanged) return
        val restored = originalProjectSdk
        originalProjectSdk = null
        projectSdkChanged = false
        runWriteActionAndWait { ProjectRootManager.getInstance(project).projectSdk = restored }
    }

    private fun isAtLeast17(jdk: Sdk): Boolean {
        val version = jdk.versionString?.let { JavaVersion.tryParse(it) } ?: return false
        return version.feature >= 17
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

private const val HEX_FORMAT_SCRIPT = "java.util.HexFormat.of()"

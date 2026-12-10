// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.scratch

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import org.jetbrains.kotlin.idea.core.script.configurations.defaultJavaHome
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import kotlin.time.Duration.Companion.seconds

@TestApplication
class KotlinScratchJdkSelectTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project

    private val testScope = CoroutineScope(SupervisorJob())
    private lateinit var testName: String

    @BeforeEach
    fun rememberTestName(testInfo: TestInfo) {
        testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false)
    }

    /**
     * The scratch coroutines must finish before the project closes.
     */
    @AfterEach
    fun cancelScope() {
        timeoutRunBlocking(60.seconds) {
            testScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun testModuleJdkOverridesSelectedJdkHome() {
        val scratchFile = createScratchFile()
        val moduleSdk = checkNotNull(ModuleRootManager.getInstance(myFixture.module).sdk) {
            "Light test fixture must expose a module SDK"
        }

        scratchFile.setModule(myFixture.module)
        scratchFile.saveOptions { copy(selectedJdkHome = "/definitely/not/a/real/jdk/home") }

        assertEquals(moduleSdk, scratchFile.jdk, "moduleJdk should resolve to the module SDK")
        assertEquals(moduleSdk, scratchFile.jdk, "selectedJdk must prefer moduleJdk over the persisted home")
        assertEquals(
            moduleSdk.homePath,
            scratchModuleSdkHome(project, scratchFile.virtualFile),
            "editor jdkSupplier path must mirror moduleJdk",
        )
    }

    @Test
    fun testSelectedJdkHomeUsedWhenNoModule() {
        val scratchFile = createScratchFile()
        scratchFile.setModule(null)
        scratchFile.saveOptions { copy(selectedJdkHome = null) }

        assertNotNull(
            defaultJavaHome,
            "defaultJavaHome must resolve from JAVA_HOME / java.home in the test JVM",
        )
        assertEquals(
            defaultJavaHome,
            scratchFile.jdk?.homePath,
            "selectedJdk must fall back to defaultJdk (i.e., defaultJavaHome)",
        )
    }

    @Test
    fun testModuleJdkIsNullWhenBoundModuleHasNoJavaSdk() {
        val scratchFile = createScratchFile()
        scratchFile.setModule(myFixture.module)
        val originalSdk = ModuleRootManager.getInstance(myFixture.module).sdk
        WriteAction.runAndWait<RuntimeException> {
            ModuleRootManager.getInstance(myFixture.module).modifiableModel.apply {
                sdk = null
                commit()
            }
        }
        try {
            assertNull(
                scratchFile.jdk,
                "moduleJdk must be null while the bound module has no SDK (combobox would stay enabled)",
            )
        } finally {
            val restore = originalSdk ?: ProjectJdkTable.getInstance().allJdks.firstOrNull()
            if (restore != null) {
                WriteAction.runAndWait<RuntimeException> {
                    ModuleRootManager.getInstance(myFixture.module).modifiableModel.apply {
                        sdk = restore
                        commit()
                    }
                }
            }
        }
    }

    private fun createScratchFile(): KotlinScratchFile {
        val name = "KotlinScratchJdkSelectTest_$testName.txt"
        val vFile = myFixture.configureByText(name, "").virtualFile
        return KotlinScratchFile(project, vFile, testScope)
    }

    companion object {
        private val projectFixture = lightJavaProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk())
    }
}

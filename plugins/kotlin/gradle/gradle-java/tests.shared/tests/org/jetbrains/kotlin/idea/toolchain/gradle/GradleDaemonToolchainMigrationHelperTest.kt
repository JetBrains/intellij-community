// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.toolchain.gradle

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.idea.IJIgnore
import com.intellij.openapi.application.readAction
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.JAVA_HOME
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil.withRegisteredSdks
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.runBlocking
import org.jetbrains.jps.model.java.JdkVersionDetector
import org.jetbrains.kotlin.idea.gradleCodeInsightCommon.getTopLevelBuildScriptSettingsPsiFile
import org.jetbrains.kotlin.idea.gradleJava.toolchain.GradleDaemonJvmCriteriaMigrationHelper
import org.jetbrains.plugins.gradle.importing.GradleProjectSdkResolverTestFixture
import org.jetbrains.plugins.gradle.importing.gradleProjectSdkResolverFixture
import org.jetbrains.plugins.gradle.properties.GradleDaemonJvmPropertiesFile
import org.jetbrains.plugins.gradle.service.execution.GradleDaemonJvmCriteria
import org.jetbrains.plugins.gradle.util.toJvmCriteria
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.util.concurrent.TimeUnit
import kotlin.io.path.Path

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleDaemonToolchainMigrationHelperTest(gradleVersion: String) {

    private val importingFixture = gradleImportingFixture(gradleVersion, GradleProjectSdkResolverTestFixture.IMPORTING_OPTIONS)
    private val importing by importingFixture
    private val sdkResolver by importingFixture.gradleProjectSdkResolverFixture()

    @Test
    @TargetVersions("8.8+")
    @IJIgnore(issue = "IDEA-369675")
    fun `test Given project When migrate to Daemon toolchain Then criteria is maintained`(): Unit = runBlocking {
        val jdk = sdkResolver.resolveRealTestSdk()
        val jdkInfo = JdkVersionDetector.getInstance().detectJdkVersionInfo(jdk.homePath!!)
        check(jdkInfo != null)
        sdkResolver.createGradleSubProject()

        sdkResolver.environment.withVariables(JAVA_HOME to jdk.homePath) {
            withRegisteredSdks(jdk) {
                sdkResolver.loadProject()
                GradleDaemonJvmPropertiesFile.getProperties(Path(importing.projectPath))
                    .let {
                        assertNull(it.version)
                        assertNull(it.vendor)
                    }

                GradleDaemonJvmCriteriaMigrationHelper.migrateToDaemonJvmCriteria(importing.project, importing.projectPath)
                    .get(1, TimeUnit.MINUTES)

                assertFoojayPluginIsApplied()
                assertDaemonJvmProperties(jdkInfo.toJvmCriteria())
            }
        }
    }

    private suspend fun assertFoojayPluginIsApplied() {
        readAction {
            val settingsFile = getTopLevelBuildScriptSettingsPsiFile(importing.project, importing.projectPath)!!
            settingsFile.text.contains("org.gradle.toolchains.foojay-resolver-convention")
        }
    }

    private fun assertDaemonJvmProperties(expectedCriteria: GradleDaemonJvmCriteria) {
        val properties = GradleDaemonJvmPropertiesFile.getProperties(Path(importing.projectPath))
        Assertions.assertNotNull(properties)
        Assertions.assertEquals(expectedCriteria, properties!!.criteria)
    }
}
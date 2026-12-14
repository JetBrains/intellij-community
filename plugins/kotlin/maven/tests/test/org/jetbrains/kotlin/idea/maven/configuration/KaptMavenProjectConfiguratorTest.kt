// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.maven.configuration

import com.intellij.maven.testFramework.fixtures.MavenVersionArguments
import com.intellij.maven.testFramework.fixtures.testRootDisposable
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.project.modules
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.lang.JavaVersion
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion
import org.jetbrains.kotlin.idea.configuration.NotificationMessageCollector
import org.jetbrains.kotlin.idea.maven.AbstractMavenImportingTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils.TestFile
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.ArgumentsSource

@TestApplication
@ParameterizedClass
@ArgumentsSource(MavenVersionArguments::class)
class KaptMavenProjectConfiguratorTest(mavenVersion: String, modelVersion: String) :
    AbstractMavenImportingTest(mavenVersion, modelVersion) {

    override val testRoot: String
        get() = "maven/tests/testData/kapt/configurator/"

    @Test
    fun testConfigureKotlinAddsKaptToChildModuleWithProcessorVersion() = runBlocking {
        doMultiFileTest()
    }

    @Test
    fun testConfigureKotlinAddsKaptToChildModuleWithManagedProcessorVersion() = runBlocking {
        doMultiFileTest()
    }

    override fun doTestAction(mainFile: TestFile) {
        runInEdtAndWait {
            setMockJdkForAllModules()
            KotlinJavaMavenConfigurator().doInternalConfigure(
                project,
                IdeKotlinVersion.get(KOTLIN_VERSION),
                project.modules.toList(),
                NotificationMessageCollector.create(project),
                KotlinJavaMavenConfigurator().notificationHolder(project),
                emptyMap(),
                emptyMap(),
            ).build()
        }
    }

    private fun setMockJdkForAllModules() {
        val jdk = IdeaTestUtil.getMockJdk(JavaVersion.compose(17))
        WriteAction.runAndWait<RuntimeException> { ProjectJdkTable.getInstance().addJdk(jdk, maven.testRootDisposable) }
        project.modules.forEach { ModuleRootModificationUtil.setModuleSdk(it, jdk) }
    }

    companion object {
        const val KOTLIN_VERSION = "2.4.0"
    }
}

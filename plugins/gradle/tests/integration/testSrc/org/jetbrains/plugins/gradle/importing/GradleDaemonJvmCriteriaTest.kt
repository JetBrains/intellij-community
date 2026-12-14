// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.testFramework.junit5.TestApplication
import org.gradle.internal.jvm.inspection.JvmVendor.KnownJvmVendor.JETBRAINS
import org.jetbrains.plugins.gradle.frameworkSupport.settingsScript.GradleSettingScriptBuilder
import org.jetbrains.plugins.gradle.properties.GradleDaemonJvmPropertiesFile
import org.jetbrains.plugins.gradle.service.execution.GradleDaemonJvmCriteria
import org.jetbrains.plugins.gradle.service.execution.GradleDaemonJvmHelper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.util.concurrent.TimeUnit

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleDaemonJvmCriteriaTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  @Test
  @TargetVersions("8.8+")
  fun testUpdatingDaemonJvmCriteria() {
    importing.createSettingsFile {
      withJavaToolchainPlugin()
    }
    importing.importProject()

    val daemonJvmCriteria = GradleDaemonJvmCriteria("17", JETBRAINS.asJvmVendor())
    GradleDaemonJvmHelper.updateProjectDaemonJvmCriteria(importing.project, importing.projectRoot.path, daemonJvmCriteria)
      .get(1, TimeUnit.MINUTES)

    assertEquals(daemonJvmCriteria, GradleDaemonJvmPropertiesFile.getProperties(importing.projectRoot.toNioPath()).criteria)
  }

  companion object {

    private const val JAVA_TOOLCHAIN_REPOSITORY = "custom"
    private const val JAVA_TOOLCHAIN_SERVER = "https://server.com"

    private fun GradleSettingScriptBuilder<*>.withJavaToolchainPlugin() {
      assert(GradleDaemonJvmHelper.isDaemonJvmCriteriaSupported(gradleVersion))
      addCode("""
        |import java.util.Optional
        |
        |abstract class JavaToolchainPlugin implements Plugin<Settings> {
        |
        |    @Inject
        |    protected abstract JavaToolchainResolverRegistry getJavaToolchainResolverRegistry()
        |
        |    void apply(Settings settings) {
        |        javaToolchainResolverRegistry.register(Resolver)
        |        settings.plugins.apply('jvm-toolchain-management')
        |        settings.toolchainManagement.jvm.javaRepositories.repository('$JAVA_TOOLCHAIN_REPOSITORY') {
        |            resolverClass = Resolver
        |        }
        |    }
        |
        |    abstract static class Resolver implements JavaToolchainResolver {
        |        @Override
        |        Optional<JavaToolchainDownload> resolve(JavaToolchainRequest request) {
        |            return Optional.of(JavaToolchainDownload.fromUri(URI.create('$JAVA_TOOLCHAIN_SERVER')))
        |        }
        |    }
        |}
        |
        |apply plugin: JavaToolchainPlugin
      """.trimMargin())
    }
  }
}
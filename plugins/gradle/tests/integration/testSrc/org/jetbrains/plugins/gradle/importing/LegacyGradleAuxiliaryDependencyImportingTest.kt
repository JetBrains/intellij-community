// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.importing.GradleAuxiliaryDependencyImportingTestFixture.TestScenario
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource

@TestApplication
@ParameterizedClass(name = "gradleVersion={0}, settings={1}", quoteTextArguments = false)
@MethodSource("org.jetbrains.plugins.gradle.importing.GradleAuxiliaryDependencyImportingTestFixture#testParameters")
class LegacyGradleAuxiliaryDependencyImportingTest(gradleVersion: String, settings: TestScenario)
  : GradleAuxiliaryDependencyImportingTest(gradleVersion, settings) {

  private companion object {
    private const val LEGACY_RESOLVER_PROPERTY_KEY = "-Didea.gradle.daemon.legacy.dependency.resolver=true"
  }

  override fun configureGradleVmOptions(options: MutableSet<String>) {
    super.configureGradleVmOptions(options)
    options.add(LEGACY_RESOLVER_PROPERTY_KEY)
  }
}
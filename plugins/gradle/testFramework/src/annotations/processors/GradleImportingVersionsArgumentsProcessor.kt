// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.testFramework.annotations.processors

import com.intellij.gradle.testFramework.GradleImportingTestVersions
import com.intellij.gradle.testFramework.annotations.ArgumentsProcessor
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.support.ParameterDeclarations
import java.util.stream.Stream

class GradleImportingVersionsArgumentsProcessor : ArgumentsProcessor<GradleImportingVersionsSource> {

  private lateinit var annotation: GradleImportingVersionsSource

  override fun accept(annotation: GradleImportingVersionsSource) {
    this.annotation = annotation
  }

  override fun provideArguments(parameters: ParameterDeclarations, context: ExtensionContext): Stream<out Arguments> {
    val versions = if (annotation.value.isNotEmpty()) annotation.value.toList() else GradleImportingTestVersions.supportedGradleVersions()
    val limitedVersions = if (annotation.last > 0) versions.takeLast(annotation.last) else versions
    return limitedVersions.stream().map { Arguments.of(it) }
  }
}

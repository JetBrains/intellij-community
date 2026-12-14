// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.service

import com.intellij.gradle.testFramework.GradleTestVersions
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.gradle.util.GradleVersion.version
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.io.BufferedReader
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.listDirectoryEntries

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleInstallationManagerImportingTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  @Test
  fun testGetGradleHome(): Unit = runBlocking {
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .generate()
    )
    val actualGradleHome = GradleInstallationManager.getInstance().getGradleHomePath(importing.project, importing.projectPath)
    assertThat(calculateGradleDistributionRoot()).contains(actualGradleHome)
  }

  @Test
  fun testGetGradleJvmPath(): Unit = runBlocking {
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .generate()
    )
    val gradleJvmPath = GradleInstallationManager.getInstance().getGradleJvmPath(importing.project, importing.projectPath)
    assertEquals(Paths.get(importing.gradleJdkHome!!), Paths.get(gradleJvmPath!!))
  }

  @Test
  fun testGetGradleVersion(): Unit = runBlocking {
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .generate()
    )
    val guessedVersion = GradleInstallationManager.getGradleVersion(calculateGradleDistributionRoot().first())
    // we have to compare base versions because "-rc" versions are located in a folder without a suffix
    assertEquals(version(importing.gradleVersion).baseVersion, version(guessedVersion).baseVersion)
  }

  @Test
  fun testIsGradleSdkHome(): Unit = runBlocking {
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .generate()
    )
    assertThat(calculateGradleDistributionRoot()
                 .map { GradleInstallationManager.getInstance().isGradleSdkHome(importing.project,it) })
      .allMatch { it }
  }

  @Test
  @TargetVersions(GradleTestVersions.BASE_GRADLE_VERSION)
  fun testGetClassRoots(): Unit = runBlocking {
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .generate()
    )
    val actual = GradleInstallationManager.getInstance().getClassRoots(importing.project, importing.projectPath)
                  ?.stream()
                  ?.map { it.fileName.toString() }
                  ?.toList() ?: throw IllegalStateException("Gradle class roots must not be null")
    val expected = getExpectedGradleClassRoots()
    assertThat(actual).containsExactlyInAnyOrderElementsOf(expected)
  }

  private fun calculateGradleDistributionRoot(): List<Path> {
    val distributionFolder = importing.gradleUserHome.resolve("wrapper/dists/gradle-${importing.gradleVersion}-bin/")
    val entries = distributionFolder.listDirectoryEntries()
    if (entries.size != 1) {
      println("WARN: Unexpected number of entries in the distribution folder: ${entries.size}")
      entries.forEach { println(it) }
    }
    // we don't want to calculate the hash to be able to resolve the folder by its name
    // val firstDistributionFolder = entries.first()
    return entries.map { it.resolve("gradle-${importing.gradleVersion}") }
  }

  private fun getExpectedGradleClassRoots(): List<String> {
    return this.javaClass.classLoader
             .getResourceAsStream("gradleClassRoots.txt")
             ?.bufferedReader(Charsets.UTF_8)?.use(BufferedReader::readText)
             ?.split("\n")
           ?: throw IllegalArgumentException()
  }
}
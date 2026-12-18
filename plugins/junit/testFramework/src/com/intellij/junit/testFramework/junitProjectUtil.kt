// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.junit.testFramework

import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.project.IntelliJProjectConfiguration
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.MavenDependencyUtil
import com.intellij.util.PathUtil
import java.io.File
import java.nio.file.Path

fun ModifiableRootModel.addJUnit3Library() {
  // The JUnit 4 jar holds the JUnit 3 API.
  val libraryJar = Path.of(IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.junit4", "JUnit4").classesPaths.single())
  PsiTestUtil.addLibrary(this, "junit3", libraryJar.parent.toString(), libraryJar.fileName.toString())
}

fun ModifiableRootModel.addJUnit4Library() {
  val libraryJar = Path.of(IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.junit4", "JUnit4").classesPaths.single())
  PsiTestUtil.addLibrary(this, "junit4", libraryJar.parent.toString(), libraryJar.fileName.toString())
}

fun ModifiableRootModel.addHamcrestLibrary() {
  val jar = File(PathUtil.getJarPathForClass(org.hamcrest.MatcherAssert::class.java))
  PsiTestUtil.addLibrary(this, "hamcrest-core", jar.parent, jar.name)
  val libraryJar = Path.of(IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.hamcrest", "hamcrest").classesPaths.single())
  PsiTestUtil.addLibrary(this, "hamcrest-library", libraryJar.parent.toString(), libraryJar.fileName.toString())
}

fun ModifiableRootModel.addJUnitPioneerLibrary(version: String = "2.3.0") {
  MavenDependencyUtil.addFromMaven(this, "org.junit-pioneer:junit-pioneer:$version")
}

fun ModifiableRootModel.addJUnit5Library(version: String = "5.12.0") {
  MavenDependencyUtil.addFromMaven(this, "org.junit.jupiter:junit-jupiter-api:$version")
  MavenDependencyUtil.addFromMaven(this, "org.junit.jupiter:junit-jupiter-params:$version")
  MavenDependencyUtil.addFromMaven(this, "org.junit.platform:junit-platform-suite-api:${mapJUnit5VersionToPlatformVersion(version)}")
}

private fun mapJUnit5VersionToPlatformVersion(version: String): String {
  if (version.startsWith("6.")) return version
  if (version.startsWith("5.")) return "1." + version.substring(2)
  throw IllegalArgumentException("Unsupported JUnit 5 version: $version")
}
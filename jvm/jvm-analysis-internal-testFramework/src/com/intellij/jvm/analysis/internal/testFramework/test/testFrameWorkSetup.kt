package com.intellij.jvm.analysis.internal.testFramework.test

import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.project.IntelliJProjectConfiguration
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.MavenDependencyUtil
import com.intellij.util.PathUtil
import java.io.File
import java.nio.file.Path

internal fun ModifiableRootModel.addTestNGLibrary(version: String = "7.10.2") {
  MavenDependencyUtil.addFromMaven(this, "org.testng:testng:$version")
}

internal fun ModifiableRootModel.addJUnit3Library() {
  // The JUnit 4 jar holds the JUnit 3 API.
  val libraryJar = Path.of(IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.junit4", "JUnit4").classesPaths.single())
  PsiTestUtil.addLibrary(this, "junit3", libraryJar.parent.toString(), libraryJar.fileName.toString())
}

internal fun ModifiableRootModel.addJUnit4Library() {
  val libraryJar = Path.of(IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.junit4", "JUnit4").classesPaths.single())
  PsiTestUtil.addLibrary(this, "junit4", libraryJar.parent.toString(), libraryJar.fileName.toString())
}

internal fun ModifiableRootModel.addHamcrestLibrary() {
  val jar = File(PathUtil.getJarPathForClass(org.hamcrest.MatcherAssert::class.java))
  PsiTestUtil.addLibrary(this, "hamcrest-core", jar.parent, jar.name)
  val libraryJar = Path.of(IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.hamcrest", "hamcrest").classesPaths.single())
  PsiTestUtil.addLibrary(this, "hamcrest-library", libraryJar.parent.toString(), libraryJar.fileName.toString())
}

internal fun ModifiableRootModel.addJUnit5Library(version: String = "5.9.1") {
  MavenDependencyUtil.addFromMaven(this, "org.junit.jupiter:junit-jupiter-api:$version")
  MavenDependencyUtil.addFromMaven(this, "org.junit.jupiter:junit-jupiter-params:$version")
}

internal fun ModifiableRootModel.addJUnitSuiteLibrary(version: String = "6.0.0") {
  MavenDependencyUtil.addFromMaven(this, "org.junit.platform:junit-platform-suite-api:$version")
}

internal fun ModifiableRootModel.addAssertJLibrary(version: String = "3.24.2") {
  MavenDependencyUtil.addFromMaven(this, "org.assertj:assertj-core:$version")
}

internal fun ModifiableRootModel.addMockitoLibrary(version: String = "1.10.19") {
  MavenDependencyUtil.addFromMaven(this, "org.mockito:mockito-all:$version")
}

internal fun ModifiableRootModel.addEasyMockLibrary(version: String = "5.2.0") {
  MavenDependencyUtil.addFromMaven(this, "org.easymock:easymock:$version")
}

internal fun ModifiableRootModel.addMockKLibrary(version: String = "1.13.10") {
  MavenDependencyUtil.addFromMaven(this, "io.mockk:mockk-jvm:$version")
}
// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.roots

import com.intellij.openapi.Disposable
import com.intellij.openapi.module.Module
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.jps.model.module.UnknownSourceRootType
import org.jetbrains.jps.model.serialization.JpsModelSerializerExtension
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

@TestApplication
class CustomSourceRootTypeTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  @TempDir
  lateinit var tempDirectory: Path

  @TestDisposable
  lateinit var disposable: Disposable

  lateinit var module: Module

  @BeforeEach
  fun setUp() {
    tempDirectory = tempDirectory.toRealPath()
    module = projectFixture.get().createModule()
    JpsModelSerializerExtension.getExtensions()
  }

  @Test
  fun `load unload custom source root`() {
    val srcDir = projectDirFixture.get().newVirtualDirectory("src")
    runWithRegisteredExtension {
      val model = createModifiableModel(module)
      model.addContentEntry(srcDir).addSourceFolder(srcDir, TestCustomSourceRootType.INSTANCE, TestCustomSourceRootProperties("hello"))
      val committed = commitModifiableRootModel(model)
      val sourceFolder = committed.contentEntries.single().sourceFolders.single()
      assertThat(sourceFolder.file).isEqualTo(srcDir)
      assertThat(sourceFolder.rootType).isEqualTo(TestCustomSourceRootType.INSTANCE)
      assertThat((sourceFolder.jpsElement.properties as TestCustomSourceRootProperties).testString).isEqualTo("hello")
    }

    val sourceFolderWithUnknownType = ModuleRootManager.getInstance(module).contentEntries.single().sourceFolders.single()
    assertThat(sourceFolderWithUnknownType.file).isEqualTo(srcDir)
    assertThat(sourceFolderWithUnknownType.rootType).isInstanceOf(UnknownSourceRootType::class.java)

    TestCustomRootModelSerializerExtension.registerTestCustomSourceRootType(Files.createTempDirectory(tempDirectory, "").toFile(), disposable)
    val sourceFolder = ModuleRootManager.getInstance(module).contentEntries.single().sourceFolders.single()
    assertThat(sourceFolder.file).isEqualTo(srcDir)
    assertThat(sourceFolder.rootType).isEqualTo(TestCustomSourceRootType.INSTANCE)
    assertThat((sourceFolder.jpsElement.properties as TestCustomSourceRootProperties).testString).isEqualTo("hello")
  }

  @Test
  fun `edit custom root properties`() {
    TestCustomRootModelSerializerExtension.registerTestCustomSourceRootType(Files.createTempDirectory(tempDirectory, "").toFile(), disposable)
    val srcDir = projectDirFixture.get().newVirtualDirectory("src")
    val committed = run {
      val model = createModifiableModel(module)
      model.addContentEntry(srcDir).addSourceFolder(srcDir, TestCustomSourceRootType.INSTANCE, TestCustomSourceRootProperties("foo"))
      val sourceFolder = model.contentEntries.single().sourceFolders.single()
      assertThat(sourceFolder.rootType).isEqualTo(TestCustomSourceRootType.INSTANCE)
      assertThat(sourceFolder.customRootProperties).isEqualTo("foo")
      sourceFolder.customRootProperties = "bar"
      assertThat(model.contentEntries.single().sourceFolders.single().customRootProperties).isEqualTo("bar")
      commitModifiableRootModel(model)
    }

    assertThat(committed.contentEntries.single().sourceFolders.single().customRootProperties).isEqualTo("bar")

    val committed2 = run {
      val model = createModifiableModel(module)
      val contentEntry = model.contentEntries.single()
      val sourceFolder = contentEntry.sourceFolders.single()
      assertThat(sourceFolder.customRootProperties).isEqualTo("bar")
      sourceFolder.customRootProperties = "baz"
      assertThat(sourceFolder.customRootProperties).isEqualTo("baz")
      assertThat(contentEntry.sourceFolders.single().customRootProperties).isEqualTo("baz")
      assertThat(model.contentEntries.single().sourceFolders.single().customRootProperties).isEqualTo("baz")
      commitModifiableRootModel(model)
    }

    assertThat(committed2.contentEntries.single().sourceFolders.single().customRootProperties).isEqualTo("baz")
  }

  @Test
  fun `discard changes in custom properties if model is disposed`() {
    TestCustomRootModelSerializerExtension.registerTestCustomSourceRootType(Files.createTempDirectory(tempDirectory, "").toFile(), disposable)
    val srcDir = projectDirFixture.get().newVirtualDirectory("src")
    val committed = run {
      val model = createModifiableModel(module)
      model.addContentEntry(srcDir).addSourceFolder(srcDir, TestCustomSourceRootType.INSTANCE, TestCustomSourceRootProperties("foo"))
      commitModifiableRootModel(model)
    }

    assertThat(committed.contentEntries.single().sourceFolders.single().customRootProperties).isEqualTo("foo")

    run {
      val model = createModifiableModel(module)
      model.contentEntries.single().sourceFolders.single().customRootProperties = "bar"
      assertThat(model.contentEntries.single().sourceFolders.single().customRootProperties).isEqualTo("bar")
      model.dispose()
    }

    assertThat(committed.contentEntries.single().sourceFolders.single().customRootProperties).isEqualTo("foo")
  }

  private var SourceFolder.customRootProperties: String?
    get() = (jpsElement.properties as TestCustomSourceRootProperties).testString
    set(value) {
      (jpsElement.properties as TestCustomSourceRootProperties).testString = value
    }

  private fun runWithRegisteredExtension(action: () -> Unit) {
    val disposable = Disposer.newDisposable()
    TestCustomRootModelSerializerExtension.registerTestCustomSourceRootType(Files.createTempDirectory(tempDirectory, "").toFile(), disposable)
    try {
      action()
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

}
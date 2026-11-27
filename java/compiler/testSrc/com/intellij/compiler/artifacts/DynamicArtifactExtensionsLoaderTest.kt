// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.artifacts

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.module.impl.ProjectLoadingErrorsHeadlessNotifier
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.packaging.artifacts.Artifact
import com.intellij.packaging.artifacts.ArtifactManager
import com.intellij.packaging.artifacts.ArtifactProperties
import com.intellij.packaging.artifacts.ArtifactPropertiesProvider
import com.intellij.packaging.artifacts.ArtifactType
import com.intellij.packaging.elements.CompositePackagingElement
import com.intellij.packaging.elements.PackagingElement
import com.intellij.packaging.elements.PackagingElementFactory
import com.intellij.packaging.elements.PackagingElementOutputKind
import com.intellij.packaging.elements.PackagingElementType
import com.intellij.packaging.impl.artifacts.InvalidArtifactType
import com.intellij.packaging.impl.artifacts.PlainArtifactType
import com.intellij.packaging.ui.ArtifactEditorContext
import com.intellij.packaging.ui.ArtifactPropertiesEditor
import com.intellij.packaging.ui.PackagingElementPresentation
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ui.EmptyIcon
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.function.Supplier
import javax.swing.Icon

@TestApplication
class DynamicArtifactExtensionsLoaderTest {
  private val projectFixture = projectFixture(openAfterCreation = true)

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  @BeforeEach
  fun setUp() {
    ProjectLoadingErrorsHeadlessNotifier.setErrorHandler(testRootDisposable) {}
  }

  @Test
  fun `test unload and load artifact type`() {
    ProjectLoadingErrorsHeadlessNotifier.setErrorHandler(testRootDisposable) {}
    val artifactManager = ArtifactManager.getInstance(projectFixture.get())
    runWithRegisteredExtension(MockArtifactType(), ArtifactType.EP_NAME) {
      artifactManager.addArtifact("mock", MockArtifactType.getInstance(), PackagingElementFactory.getInstance().createArtifactRootElement())
    }

    val invalid = assertThat(runReadAction { artifactManager.allArtifactsIncludingInvalid }).singleElement().actual()
    assertEquals(InvalidArtifactType.getInstance(), invalid.artifactType)
    assertEquals("mock", invalid.name)
    registerExtension(MockArtifactType(), ArtifactType.EP_NAME, testRootDisposable)
    assertThat(runReadAction { artifactManager.allArtifactsIncludingInvalid }).hasSize(1)
    val artifact = assertThat(runReadAction { artifactManager.getArtifactsByType(MockArtifactType.getInstance()) }).singleElement().actual()
    assertEquals("mock", artifact.name)
  }

  @Test
  fun `test unload and load packaging element type`() {
    val artifactManager = ArtifactManager.getInstance(projectFixture.get())
    runWithRegisteredExtension(MockPackagingElementType(), PackagingElementType.EP_NAME) {
      val root = PackagingElementFactory.getInstance().createArtifactRootElement()
      root.addFirstChild(MockPackagingElement().apply { this.state.data = "data" })
      artifactManager.addArtifact("mock", PlainArtifactType.getInstance(), root)
    }

    val invalid = assertThat(runReadAction { artifactManager.allArtifactsIncludingInvalid }).singleElement().actual()
    assertEquals(InvalidArtifactType.getInstance(), invalid.artifactType)
    assertEquals("mock", invalid.name)

    registerExtension(MockPackagingElementType(), PackagingElementType.EP_NAME, testRootDisposable)
    assertThat(runReadAction { artifactManager.allArtifactsIncludingInvalid }).hasSize(1)
    val artifact = assertThat(runReadAction { artifactManager.getArtifactsByType(PlainArtifactType.getInstance()) }).singleElement().actual()
    assertEquals("mock", artifact.name)
    assertThat(runReadAction { artifact.rootElement.children }).isEmpty()
  }

  @Test
  fun `test unload and load artifact properties`() {
    val artifactManager = ArtifactManager.getInstance(projectFixture.get())
    runWithRegisteredExtension(MockArtifactPropertiesProvider(), ArtifactPropertiesProvider.EP_NAME) {
      val model = artifactManager.createModifiableModel()
      val artifact = model.addArtifact("mock", PlainArtifactType.getInstance())
      artifact.setProperties(MockArtifactPropertiesProvider.getInstance(), MockArtifactProperties().apply { data = "data" })
      runWriteAction { model.commit() }
    }

    val invalid = assertThat(runReadAction { artifactManager.allArtifactsIncludingInvalid }).singleElement().actual()
    assertEquals(InvalidArtifactType.getInstance(), invalid.artifactType)
    assertEquals("mock", invalid.name)

    registerExtension(MockArtifactPropertiesProvider(), ArtifactPropertiesProvider.EP_NAME, testRootDisposable)
    assertThat(runReadAction { artifactManager.allArtifactsIncludingInvalid }).hasSize(1)
    val artifact = assertThat(runReadAction { artifactManager.getArtifactsByType(PlainArtifactType.getInstance()) }).singleElement().actual()
    assertEquals("mock", artifact.name)
    val properties = runReadAction { artifact.getProperties(MockArtifactPropertiesProvider.getInstance()) }
    assertEquals("data", (properties as MockArtifactProperties).data)
  }

  private inline fun <T : Any> runWithRegisteredExtension(extension: T, extensionPoint: ExtensionPointName<T>, action: () -> Unit) {
    val disposable = Disposer.newDisposable()
    registerExtension(extension, extensionPoint, disposable)
    try {
      action()
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  private fun <T : Any> registerExtension(type: T, extensionPointName: ExtensionPointName<T>, disposable: Disposable) {
    val artifactTypeDisposable = Disposer.newDisposable()
    Disposer.register(disposable, Disposable {
      runWriteAction {
        Disposer.dispose(artifactTypeDisposable)
      }
    })
    extensionPointName.point.registerExtension(type, artifactTypeDisposable)
  }
}

private class MockArtifactType : ArtifactType("mock", Supplier { "Mock" }) {
  companion object {
    fun getInstance() = EP_NAME.findExtension(MockArtifactType::class.java)!!
  }

  override fun getIcon(): Icon = EmptyIcon.ICON_16

  override fun getDefaultPathFor(kind: PackagingElementOutputKind): String = ""

  override fun createRootElement(artifactName: String): CompositePackagingElement<*> {
    return PackagingElementFactory.getInstance().createArtifactRootElement()
  }
}

private class MockPackagingElement : PackagingElement<MockPackagingElementState>(PackagingElementType.EP_NAME.findExtensionOrFail(MockPackagingElementType::class.java)) {
  private val state: MockPackagingElementState = MockPackagingElementState("")

  override fun getState(): MockPackagingElementState = state

  override fun loadState(state: MockPackagingElementState) {
    this.state.data = state.data
  }

  override fun isEqualTo(element: PackagingElement<*>): Boolean = (element as? MockPackagingElement)?.state?.data == state.data

  override fun createPresentation(context: ArtifactEditorContext): PackagingElementPresentation {
    throw UnsupportedOperationException()
  }
}

private class MockPackagingElementState(var data: String = "")

private class MockPackagingElementType : PackagingElementType<MockPackagingElement>("mock-element", Supplier { "Mock Element" }) {
  override fun canCreate(context: ArtifactEditorContext, artifact: Artifact): Boolean = true

  override fun chooseAndCreate(context: ArtifactEditorContext,
                               artifact: Artifact,
                               parent: CompositePackagingElement<*>): List<PackagingElement<*>> {
    throw UnsupportedOperationException()
  }

  override fun createEmpty(project: Project): MockPackagingElement {
    return MockPackagingElement()
  }
}

internal class MockArtifactProperties : ArtifactProperties<MockArtifactProperties>() {
  var data: String = ""

  override fun getState(): MockArtifactProperties {
    return this
  }

  override fun loadState(state: MockArtifactProperties) {
    data = state.data
  }

  override fun createEditor(context: ArtifactEditorContext): ArtifactPropertiesEditor {
    throw UnsupportedOperationException()
  }
}

internal class MockArtifactPropertiesProvider : ArtifactPropertiesProvider("mock-properties") {
  companion object {
    fun getInstance(): MockArtifactPropertiesProvider = EP_NAME.findExtensionOrFail(MockArtifactPropertiesProvider::class.java)
  }

  override fun createProperties(artifactType: ArtifactType): ArtifactProperties<*> = MockArtifactProperties()
}
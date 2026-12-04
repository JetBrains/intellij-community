package com.intellij.driver.sdk.remoteDev

import com.intellij.driver.client.Driver
import com.intellij.driver.sdk.Editor
import com.intellij.driver.sdk.ui.components.common.EditorComponentImpl
import com.intellij.driver.sdk.ui.remote.Component


class EditorComponentImplBeControlBuilder : BeControlBuilder {
  override fun build(driver: Driver, frontendComponent: Component, backendComponent: Component): Component {
    return EditorComponentImplBeControl(driver, frontendComponent, backendComponent)
  }
}

class EditorComponentImplBeControl(
  driver: Driver,
  frontendComponent: Component,
  backendComponent: Component,
) : BeControlComponentBase(driver, frontendComponent, backendComponent), EditorComponentImpl {
  /**
   * The frontend editor of this control.
   *
   * The frontend component is the editor itself for a console, or it holds the editor as a child.
   */
  private val frontendEditorComponentImpl: EditorComponentImpl by lazy {
    val frontendEditor = if (getFrontendRef().className() == EDITOR_COMPONENT_CLASS) {
      frontendComponent
    }
    else {
      onFrontend { byJavaClass(EDITOR_COMPONENT_CLASS) }.component
    }
    driver.cast(frontendEditor, EditorComponentImpl::class)
  }

  override fun getEditor(): Editor {
    return frontendEditorComponentImpl.getEditor()
  }

  override fun isEditable() = frontendEditorComponentImpl.isEditable()
}

private const val EDITOR_COMPONENT_CLASS = "com.intellij.openapi.editor.impl.EditorComponentImpl"

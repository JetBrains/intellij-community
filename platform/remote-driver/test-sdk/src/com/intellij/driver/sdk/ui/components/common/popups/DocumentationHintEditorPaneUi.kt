package com.intellij.driver.sdk.ui.components.common.popups

import com.intellij.driver.client.Remote
import com.intellij.driver.sdk.ui.components.ComponentData
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.common.IdeaFrameUI
import com.intellij.driver.sdk.ui.components.elements.PopupUiComponent
import com.intellij.driver.sdk.ui.components.elements.WindowUiComponent
import com.intellij.driver.sdk.ui.components.elements.popup

fun IdeaFrameUI.documentationHintEditorPane(block: DocumentationHintEditorPaneUi.() -> Unit = {}): DocumentationHintEditorPaneUi =
  x(DocumentationHintEditorPaneUi::class.java) {
    byType("com.intellij.codeInsight.documentation.DocumentationHintEditorPane")
  }.apply(block)

fun WindowUiComponent.documentationPopup(block: PopupUiComponent.() -> Unit = {}): PopupUiComponent =
  popup {
    componentWithChild(byType(PopupUiComponent.POPUP_CLASS), byType("com.intellij.codeInsight.documentation.DocumentationHintEditorPane"))
  }.apply(block)

class DocumentationHintEditorPaneUi(data: ComponentData) : UiComponent(data){
  private val documentationHintEditorPaneComponent by lazy { driver.cast(component, DocumentationHintEditorPane::class)}

  fun getText(): String = documentationHintEditorPaneComponent.getText()
}

@Remote("com.intellij.codeInsight.documentation.DocumentationHintEditorPane")
interface DocumentationHintEditorPane {
  fun getText(): String
}
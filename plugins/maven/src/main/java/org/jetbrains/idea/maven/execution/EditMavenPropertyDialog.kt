// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.maven.execution

import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Pair
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import org.jetbrains.idea.maven.dom.MavenDomBundle
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.ItemEvent
import javax.swing.JComponent

open class EditMavenPropertyDialog(
  initialValue: Pair<String, String>?,
  private val availableProperties: Map<String, String>,
) : DialogWrapper(false) {
  private lateinit var nameBox: ComboBox<String>
  private lateinit var valueField: JBTextField

  init {
    title = MavenDomBundle.message(if (initialValue == null) "property.title.add" else "property.title.edit")
    init()

    installFocusListeners()
    if (initialValue != null) {
      nameBox.editor.item = initialValue.first
      valueField.text = initialValue.second
    }
    installPropertySelectionListener()
  }

  override fun createCenterPanel(): JComponent = panel {
    row(MavenDomBundle.message("property.introduce.name")) {
      nameBox = comboBox(availableProperties.keys.sorted())
        .applyToComponent { isEditable = true }
        .align(AlignX.FILL)
        .component
    }
    row(MavenDomBundle.message("property.introduce.value")) {
      valueField = textField()
        .align(AlignX.FILL)
        .component
    }
  }

  private fun installFocusListeners() {
    nameBox.addFocusListener(object : FocusAdapter() {
      override fun focusGained(e: FocusEvent) {
        nameBox.editor.selectAll()
      }
    })
    valueField.addFocusListener(object : FocusAdapter() {
      override fun focusGained(e: FocusEvent) {
        valueField.selectAll()
      }
    })
  }

  private fun installPropertySelectionListener() {
    nameBox.addItemListener { e ->
      if (e.stateChange != ItemEvent.SELECTED) return@addItemListener
      val propertyValue = availableProperties[e.item as String]
      if (propertyValue != null) valueField.text = propertyValue
    }
  }

  override fun getPreferredFocusedComponent(): JComponent = nameBox

  val value: Pair<String, String>
    get() = Pair.create(nameBox.editor.item as String, valueField.text)

  override fun getDimensionServiceKey(): String = "#org.jetbrains.idea.maven.execution.EditMavenPropertyDialog"
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import javax.swing.text.JTextComponent

/**
 * Shows the script text of a configuration in the single-line [textField].
 *
 * The field replaces each line break with a space.
 * So the [text] of an unchanged field is the stored text with its line breaks, and not the shown text.
 * A Markdown code block of several lines stays the same after the user opens and saves its configuration.
 */
internal class ShScriptTextField(private val textField: JTextComponent) {
  private var storedText: String = ""
  private var shownText: String = ""

  var text: String
    get() = if (textField.text == shownText) storedText else textField.text
    set(value) {
      textField.text = value
      storedText = value
      shownText = textField.text
    }
}

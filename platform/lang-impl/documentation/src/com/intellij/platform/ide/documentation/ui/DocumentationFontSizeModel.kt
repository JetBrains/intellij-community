// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.documentation.ui

import com.intellij.codeInsight.documentation.getDocumentationFontSize
import com.intellij.codeInsight.documentation.setDocumentationFontSize
import com.intellij.openapi.options.FontSize
import com.intellij.ui.FontSizeModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
class DocumentationFontSizeModel : FontSizeModel<FontSize> {

  private val fontSize: MutableStateFlow<FontSize> = MutableStateFlow(getDocumentationFontSize()) // initialize with current state

  override var value: FontSize
    get() = fontSize.value
    set(value) {
      setDocumentationFontSize(value) // persist modifications
      fontSize.value = value
    }

  override val values: List<FontSize>
    get() = FontSize.entries

  override val updates: StateFlow<FontSize> = fontSize.asStateFlow()
}

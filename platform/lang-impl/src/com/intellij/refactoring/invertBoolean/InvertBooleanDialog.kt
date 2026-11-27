// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.invertBoolean

import com.intellij.lang.LanguageNamesValidation
import com.intellij.lang.findUsages.DescriptiveNameUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.ui.RefactoringDialog
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.usageView.UsageViewUtil
import org.jetbrains.annotations.ApiStatus
import javax.swing.JComponent

@ApiStatus.Internal
class InvertBooleanDialog(private val element: PsiElement) : RefactoringDialog(element.project, false) {
  private lateinit var nameField: JBTextField

  init {
    title = InvertBooleanHandler.getRefactoringName()
    init()
  }

  override fun getPreferredFocusedComponent(): JComponent = nameField

  override fun doAction() {
    val name = nameField.text.trim()
    if (!LanguageNamesValidation.isIdentifier(element.language, name, myProject)) {
      CommonRefactoringUtil.showErrorMessage(InvertBooleanHandler.getRefactoringName(),
                                             RefactoringBundle.message("please.enter.a.valid.name.for.inverted.element",
                                                                       UsageViewUtil.getType(element)),
                                             helpId, myProject)
      return
    }

    invokeRefactoring(InvertBooleanProcessor(element, name))
  }

  override fun getHelpId(): String = InvertBooleanHandler.INVERT_BOOLEAN_HELP_ID

  override fun createCenterPanel(): JComponent {
    val typeString = UsageViewUtil.getType(element)
    return panel {
      row {
        label(RefactoringBundle.message("invert.0.1", typeString, DescriptiveNameUtil.getDescriptiveName(element)))
      }
      row(RefactoringBundle.message("invert.boolean.name.of.inverted.element", typeString)) {
        nameField = textField()
          .align(AlignX.FILL)
          .component
        nameField.text = if (element is PsiNamedElement) element.name else element.text
      }
    }
  }
}

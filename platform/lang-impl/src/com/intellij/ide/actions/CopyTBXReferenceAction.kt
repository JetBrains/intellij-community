// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions

import com.intellij.navigation.NAVIGATE_COMMAND
import com.intellij.navigation.NavigatorWithinProject
import com.intellij.navigation.PROJECT_NAME_KEY
import com.intellij.navigation.REFERENCE_TARGET
import com.intellij.navigation.SELECTION
import com.intellij.openapi.application.JBProtocolCommand
import com.intellij.openapi.application.JBProtocolCommandRouter
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileSystemItem
import com.intellij.util.PlatformUtils.APPCODE_PREFIX
import com.intellij.util.PlatformUtils.CLION_PREFIX
import com.intellij.util.PlatformUtils.DBE_PREFIX
import com.intellij.util.PlatformUtils.GOIDE_PREFIX
import com.intellij.util.PlatformUtils.IDEA_CE_PREFIX
import com.intellij.util.PlatformUtils.IDEA_PREFIX
import com.intellij.util.PlatformUtils.PHP_PREFIX
import com.intellij.util.PlatformUtils.PYCHARM_CE_PREFIX
import com.intellij.util.PlatformUtils.PYCHARM_EDU_PREFIX
import com.intellij.util.PlatformUtils.PYCHARM_PREFIX
import com.intellij.util.PlatformUtils.RIDER_PREFIX
import com.intellij.util.PlatformUtils.RUBY_PREFIX
import com.intellij.util.PlatformUtils.WEB_PREFIX
import com.intellij.util.PlatformUtils.getPlatformPrefix
import com.intellij.util.Urls
import com.intellij.util.concurrency.ThreadingAssertions

internal object CopyTBXReferenceAction {
  private val LOG = Logger.getInstance(CopyTBXReferenceAction::class.java)

  private val IDE_TAGS = mapOf(
    IDEA_PREFIX to "idea",
    IDEA_CE_PREFIX to "idea",
    APPCODE_PREFIX to "appcode",
    CLION_PREFIX to "clion",
    PYCHARM_PREFIX to "pycharm",
    PYCHARM_CE_PREFIX to "pycharm",
    PYCHARM_EDU_PREFIX to "pycharm",
    PHP_PREFIX to "php-storm",
    RUBY_PREFIX to "rubymine",
    WEB_PREFIX to "web-storm",
    RIDER_PREFIX to "rd",
    GOIDE_PREFIX to "goland",
    DBE_PREFIX to "dbe"
  )

  fun createJetBrainsLink(project: Project, elements: List<PsiElement>, editor: Editor?): String? {
    ThreadingAssertions.assertReadAccess()

    val tool = IDE_TAGS[getPlatformPrefix()]
    if (tool == null) {
      LOG.warn("Cannot find TBX tool for IDE: ${getPlatformPrefix()}")
      return null
    }

    val references = elements.asSequence()
      .map { psi -> FqnUtil.elementToFqn(psi, editor)?.let { fqn -> fqn to isFile(psi) } }
      .filterNotNull()
      .map { FileUtil.getLocationRelativeToUserHome(it.first, false) to it.second }
      .toMutableList()
    if (references.isEmpty() && editor != null) {
      val file = PsiDocumentManager.getInstance(project).getCachedPsiFile(editor.document)
      if (file != null) {
        val position = editor.caretModel.logicalPosition
        val path = "${FqnUtil.getFileFqn(file)}:${position.line + 1}:${position.column + 1}"
        references += path to true
      }
    }
    if (references.isEmpty()) {
      return null
    }

    val parameters = LinkedHashMap(mapOf(PROJECT_NAME_KEY to project.name))

    references.forEachIndexed { i, (reference, isFile) ->
      val navigationKey = if (isFile) NavigatorWithinProject.NavigationKeyPrefix.PATH else NavigatorWithinProject.NavigationKeyPrefix.FQN
      val index = parameterIndex(i, references.size)
      parameters += "${navigationKey}${index}" to "$reference"
    }

    if (editor != null) {
      val carets = if (editor.caretModel.supportsMultipleCarets()) editor.caretModel.allCarets else listOf(editor.caretModel.currentCaret)
      val ranges = carets.mapNotNull { caret -> getSelectionRange(editor, caret) }
      ranges.forEachIndexed { i, range ->
        val index = parameterIndex(i, ranges.size)
        parameters += "${SELECTION}${index}" to range
      }
    }

    return Urls.newFromEncoded("${JBProtocolCommand.SCHEME}://${tool}/${NAVIGATE_COMMAND}/${REFERENCE_TARGET}")
      .addParameters(parameters)
      .toExternalForm()
  }

  private fun isFile(element: PsiElement): Boolean = element is PsiFileSystemItem && FqnUtil.getQualifiedNameFromProviders(element) == null

  class ProtocolCommandRouter : JBProtocolCommandRouter {
    override fun getTarget(toolName: String, commandName: String): JBProtocolCommandRouter.Target? =
      JBProtocolCommandRouter.Target.THIS_IDE.takeIf { toolName == IDE_TAGS[getPlatformPrefix()] }
  }

  private fun parameterIndex(index: Int, size: Int): String = if (size == 1) "" else "${index + 1}"

  private fun getSelectionRange(editor: Editor, caret: Caret): String? {
    if (!caret.hasSelection()) {
      return null
    }

    val start = editor.offsetToLogicalPosition(caret.selectionStart)
    val end = editor.offsetToLogicalPosition(caret.selectionEnd)
    return "${start.line + 1}:${start.column + 1}-${end.line + 1}:${end.column + 1}"
  }
}

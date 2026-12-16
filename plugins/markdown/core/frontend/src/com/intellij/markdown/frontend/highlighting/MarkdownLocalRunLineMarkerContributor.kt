// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.frontend.highlighting

import com.intellij.execution.lineMarker.RunLineMarkerContributorBase
import com.intellij.execution.lineMarker.RunLineMarkerContributorBase.InfoBase
import com.intellij.icons.AllIcons
import com.intellij.ide.vfs.rpcId
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.project.projectId
import com.intellij.psi.PsiElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.MarkdownBundle
import org.intellij.plugins.markdown.MarkdownUsageCollector.RUNNER_EXECUTED
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.MarkdownCommandRunnerPreviewExtension
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.MarkdownCodeFenceRunner
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.MarkdownCommandWorkingDirectoryPaths
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.MarkdownRunnerContext
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.RunnerPlace
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.RunnerType
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.getMarkdownCommandWorkingDirectoryPaths
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.trimMarkdownCommandPrompt
import org.intellij.plugins.markdown.injection.aliases.CodeFenceLanguageGuesser
import org.intellij.plugins.markdown.lang.MarkdownTokenTypes
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownCodeFence
import org.intellij.plugins.markdown.lang.psi.util.hasType
import org.intellij.plugins.markdown.service.MarkdownCommandRunnerRemoteApi
import org.jetbrains.annotations.Nls
import java.awt.event.MouseEvent
import java.util.function.Supplier
import javax.swing.Icon
import javax.swing.SwingUtilities

internal class MarkdownLocalRunLineMarkerContributor : RunLineMarkerContributorBase, DumbAware {
  override fun getInfo(element: PsiElement): InfoBase? {
    val runnableFence = findRunnableFence(element) ?: return null
    val runner = runnableFence.runner
    val fence = runnableFence.toCodeFence()
    val runAction = RunCodeFenceAction(fence, runner.title(fence.fenceLanguage))
    val gutterAction: AnAction = if (runner.hasRunConfiguration()) {
      CodeFenceGutterGroup(fence, runAction, ModifyCodeFenceRunConfigurationAction(fence))
    }
    else {
      runAction
    }
    return object : InfoBase {
      override val icon = AllIcons.RunConfigurations.TestState.Run_run
      override val actions = listOf(gutterAction)
      override val tooltipProvider: (PsiElement) -> String = {
        MarkdownBundle.message("markdown.runner.launch.block.tooltip", runner.title(fence.fenceLanguage))
      }
    }
  }

  companion object {
    internal fun canRun(element: PsiElement): Boolean = findRunnableFence(element) != null

    internal fun createRunAction(element: PsiElement): AnAction? {
      val runnableFence = findRunnableFence(element) ?: return null
      val fence = runnableFence.toCodeFence()
      return RunCodeFenceAction(fence, runnableFence.runner.title(fence.fenceLanguage))
    }

    private fun findRunnableFence(element: PsiElement): RunnableFence? {
      if (!element.isValid || !element.hasType(MarkdownTokenTypes.FENCE_LANG)) return null
      if (!MarkdownCommandRunnerPreviewExtension.isEnabled()) return null
      val fenceLanguage = element.text.trim().takeIf { it.isNotEmpty() } ?: return null
      val language = CodeFenceLanguageGuesser.guessLanguageForExecution(fenceLanguage)
      val runner = MarkdownCodeFenceRunner.findRunner(language) ?: return null
      val fence = element.parent as? MarkdownCodeFence ?: return null
      val content = MarkdownCodeFence.obtainFenceContent(fence, withWhitespaces = false) ?: return null
      val sourceFile = element.containingFile.virtualFile ?: return null
      return RunnableFence(sourceFile, element.textOffset, fenceLanguage, content, language?.id == "PowerShell", runner)
    }
  }

  private class RunnableFence(
    private val sourceFile: VirtualFile,
    private val offset: Int,
    private val fenceLanguage: String,
    private val content: List<PsiElement>,
    private val isPowerShell: Boolean,
    val runner: MarkdownCodeFenceRunner,
  ) {
    fun toCodeFence(): CodeFence {
      val text = content.joinToString("") { it.text }
      val command = if (isPowerShell) text else trimMarkdownCommandPrompt(text, fenceLanguage)
      return CodeFence(sourceFile, offset, fenceLanguage, command)
    }
  }

  private class CodeFence(
    val sourceFile: VirtualFile,
    val offset: Int,
    val fenceLanguage: String,
    val command: String,
  )

  private class CodeFenceGutterGroup(
    private val fence: CodeFence,
    runAction: RunCodeFenceAction,
    modifyAction: ModifyCodeFenceRunConfigurationAction,
  ) : DefaultActionGroup(runAction, modifyAction), DumbAware {
    init {
      copyFrom(runAction)
      templatePresentation.isPerformGroup = true
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun actionPerformed(event: AnActionEvent) {
      val editor = event.getData(CommonDataKeys.EDITOR) ?: return
      val mouseEvent = event.inputEvent as? MouseEvent
      val place = if (mouseEvent?.isControlDown == true) ActionPlaces.EDITOR_GUTTER_POPUP else ActionPlaces.EDITOR_GUTTER
      val component = mouseEvent?.component ?: editor.contentComponent
      if (!component.isShowing) return
      val point = mouseEvent?.point ?: editor.offsetToXY(fence.offset.coerceIn(0, editor.document.textLength))
      val popup = ActionManager.getInstance().createActionPopupMenu(place, this)
      popup.setDataContext { event.dataContext }
      popup.component.show(component, point.x, point.y)
    }
  }

  /** Finds the runner and the working directories of the code block on the EDT, then calls [perform] with them. */
  private abstract class CodeFenceAction(
    protected val fence: CodeFence,
    text: Supplier<@Nls String>,
    icon: Icon?,
  ) : DumbAwareAction(text, icon) {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    protected abstract fun perform(runner: MarkdownCodeFenceRunner, project: Project, context: MarkdownRunnerContext)

    override fun actionPerformed(event: AnActionEvent) {
      val project = event.project ?: return
      val editor = event.getData(CommonDataKeys.EDITOR) ?: return
      val sourceFile = fence.sourceFile
      if (!sourceFile.isValid) return
      val language = CodeFenceLanguageGuesser.guessLanguageForExecution(fence.fenceLanguage)
      val runner = MarkdownCodeFenceRunner.findRunner(language) ?: return
      val mouseEvent = event.inputEvent as? MouseEvent
      val point = if (mouseEvent == null) {
        editor.offsetToXY(fence.offset.coerceIn(0, editor.document.textLength))
      }
      else {
        SwingUtilities.convertPoint(mouseEvent.component, mouseEvent.point, editor.contentComponent)
      }
      val showTargetChooser = event.place == ActionPlaces.EDITOR_GUTTER_POPUP
      fun perform(paths: MarkdownCommandWorkingDirectoryPaths) {
        if (project.isDisposed || editor.isDisposed || !sourceFile.isValid) return
        val context = MarkdownRunnerContext(
          sourceFileUrl = sourceFile.url,
          showTargetChooser = showTargetChooser,
          component = editor.contentComponent,
          x = point.x,
          y = point.y,
          workingDirectoryPaths = paths,
          fenceLanguage = fence.fenceLanguage,
        )
        perform(runner, project, context)
      }

      if (!MarkdownCommandRunnerRemoteApi.isConnected()) {
        val paths = getMarkdownCommandWorkingDirectoryPaths(project, sourceFile) ?: return
        perform(paths)
        return
      }
      val projectId = project.projectId()
      val virtualFileId = sourceFile.rpcId()
      event.coroutineScope.launch(Dispatchers.Default) {
        val api = MarkdownCommandRunnerRemoteApi.getInstance()
        val paths = api.getWorkingDirectoryPaths(projectId, virtualFileId) ?: return@launch
        withContext(Dispatchers.EDT) { perform(paths) }
      }
    }
  }

  private class RunCodeFenceAction(
    fence: CodeFence,
    private val runnerTitle: @Nls String,
  ) : CodeFenceAction(fence, { runnerTitle }, AllIcons.RunConfigurations.TestState.Run_run) {
    override fun update(event: AnActionEvent) {
      event.presentation.text = if (event.place == ActionPlaces.EDITOR_GUTTER_POPUP) {
        MarkdownBundle.message("markdown.runner.choose.terminal")
      }
      else {
        runnerTitle
      }
    }

    override fun perform(runner: MarkdownCodeFenceRunner, project: Project, context: MarkdownRunnerContext) {
      if (runner.run(fence.command, project, context)) {
        RUNNER_EXECUTED.log(project, RunnerPlace.EDITOR, RunnerType.BLOCK, runner.javaClass)
      }
    }
  }

  private class ModifyCodeFenceRunConfigurationAction(
    fence: CodeFence,
  ) : CodeFenceAction(fence, MarkdownBundle.messagePointer("markdown.runner.modify.run.configuration"), null) {
    override fun perform(runner: MarkdownCodeFenceRunner, project: Project, context: MarkdownRunnerContext) {
      runner.modifyRunConfiguration(fence.command, project, context)
    }
  }
}

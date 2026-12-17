// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.markdown

import com.intellij.lang.Language
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.utils.EelPathUtils
import com.intellij.sh.ShBundle
import com.intellij.sh.ShLanguage
import com.intellij.sh.run.ShCommandShell
import com.intellij.sh.run.ShCommandTitleUtil
import com.intellij.sh.run.ShSelectedTerminalRunner
import com.intellij.util.PathUtil
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.MarkdownCodeFenceRunner
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.MarkdownRunnerContext
import org.intellij.plugins.markdown.injection.aliases.CodeFenceLanguageGuesser
import org.intellij.plugins.markdown.service.runMarkdownCommandIfTrusted
import java.util.function.Consumer

internal class ShMarkdownRunner : MarkdownCodeFenceRunner {
  override fun isApplicable(language: Language?): Boolean =
    language != null && (language.`is`(ShLanguage.INSTANCE) || language.id == "PowerShell")

  override fun hasRunConfiguration(): Boolean = true

  override fun modifyRunConfiguration(command: String, project: Project, context: MarkdownRunnerContext) {
    runMarkdownCommandIfTrusted(project) {
      val fenceLanguage = context.fenceLanguage?.let(CodeFenceLanguageGuesser::languageOf)
      context.withWorkingDirectory(project) { directory ->
        project.service<ShMarkdownRunConfigurations>().edit(
          command, toTerminalWorkingDirectory(project, directory), configurationName(context.sourceFileUrl, fenceLanguage), ShCommandShell.of(fenceLanguage),
        )
      }
      true
    }
  }

  override fun run(command: String, project: Project, context: MarkdownRunnerContext): Boolean {
    val selectedTerminalRunner = project.getService(ShSelectedTerminalRunner::class.java) ?: return false
    return runMarkdownCommandIfTrusted(project) {
      val title = ShCommandTitleUtil.getTitle(command)
      val sourceFileUrl = context.sourceFileUrl
      val fenceLanguage = context.fenceLanguage?.let(CodeFenceLanguageGuesser::languageOf)
      val shell = ShCommandShell.of(fenceLanguage)
      fun addConfiguration(workingDirectory: String) {
        project.service<ShMarkdownRunConfigurations>().add(command, workingDirectory, configurationName(sourceFileUrl, fenceLanguage), shell)
      }
      fun createTerminal(workingDirectory: String) {
        addConfiguration(workingDirectory)
        selectedTerminalRunner.createNewTerminal(project, command, workingDirectory, title, sourceFileUrl, shell)
      }
      val runInNewTerminal = Runnable {
        context.withWorkingDirectory(project) { directory -> createTerminal(toTerminalWorkingDirectory(project, directory)) }
      }
      // A terminal without a reproducible directory gets no configuration.
      val addConfigurationOfExistingTerminal = Consumer<String?> { terminalDirectory ->
        terminalDirectory?.let(::addConfiguration)
      }
      if ((context.showTargetChooser || selectedTerminalRunner.hasTerminalStartedFrom(project, sourceFileUrl)) &&
          selectedTerminalRunner.showChooser(
            project, command, title, context.component, context.x, context.y, runInNewTerminal, addConfigurationOfExistingTerminal, shell,
          )) {
        return@runMarkdownCommandIfTrusted true
      }
      context.withWorkingDirectory(project) { directory ->
        val workingDirectory = toTerminalWorkingDirectory(project, directory)
        if (!selectedTerminalRunner.run(
            project, command, title, workingDirectory, { createTerminal(workingDirectory) }, addConfigurationOfExistingTerminal, shell,
          )) {
          createTerminal(workingDirectory)
        }
      }
      true
    }
  }

  override fun title(): String = ShBundle.message("sh.markdown.runner.title")

  /** Names the language of the block, as the UX-3913 design does: `bash` gives "Run Bash Snippet", and `pwsh` gives "Run PowerShell Snippet". */
  override fun title(fenceLanguage: String): String {
    val language = if (CodeFenceLanguageGuesser.guessLanguageForExecution(fenceLanguage)?.id == "PowerShell") {
      "PowerShell"
    }
    else {
      CodeFenceLanguageGuesser.languageOf(fenceLanguage).lowercase().replaceFirstChar { it.titlecase() }
    }
    return ShBundle.message("sh.markdown.runner.title.language", language)
  }

  private fun configurationName(sourceFileUrl: String, fenceLanguage: String?): @NlsSafe String {
    val fileName = PathUtil.getFileName(sourceFileUrl)
    return if (fenceLanguage.isNullOrEmpty()) fileName else ShBundle.message("sh.markdown.run.configuration.name", fileName, fenceLanguage)
  }

  private fun toTerminalWorkingDirectory(project: Project, directory: String): String {
    return EelPathUtils.expandUserHome(project.getEelDescriptor(), directory).toString()
  }
}

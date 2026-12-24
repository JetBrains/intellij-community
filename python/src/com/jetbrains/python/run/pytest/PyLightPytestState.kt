// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.run.pytest

import com.intellij.execution.Executor
import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.target.value.getRelativeTargetPath
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestLocator
import com.intellij.execution.ui.ConsoleView
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.python.PythonHelper
import com.jetbrains.python.ast.PyAstClass
import com.jetbrains.python.ast.PyAstFile
import com.jetbrains.python.ast.PyAstFunction
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtilCore
import com.jetbrains.python.console.PythonDebugLanguageConsoleView
import com.jetbrains.python.run.PythonExecution
import com.jetbrains.python.run.PythonRunConfiguration
import com.jetbrains.python.run.PythonScriptCommandLineState
import com.jetbrains.python.run.appendToPythonPath
import com.jetbrains.python.run.prepareHelperScriptExecution
import com.jetbrains.python.run.target.HelpersAwareTargetEnvironmentRequest

/** Whether [configuration] runs pytest in JetBrains Focus with a console that can show the test tree. */
internal fun isLightPytestRun(configuration: PythonRunConfiguration): Boolean =
  configuration.isModuleMode && configuration.scriptName == PYTEST_MODULE &&
  !configuration.emulateTerminal() && !configuration.showCommandLineAfterwards() && !configuration.isRedirectInput &&
  !hasPythonTestConfigurations()

/** Runs pytest through the helper that reports the test events, and shows them as a tree. */
internal class PyLightPytestState(
  private val configuration: PythonRunConfiguration,
  environment: ExecutionEnvironment,
) : PythonScriptCommandLineState(configuration, environment) {
  init {
    // A terminal wraps long lines, which breaks the service messages.
    setRunWithPty(false)
  }

  override fun buildPythonExecution(helpersAwareRequest: HelpersAwareTargetEnvironmentRequest): PythonExecution {
    val request = helpersAwareRequest.targetEnvironmentRequest
    val execution = prepareHelperScriptExecution(PythonHelper.PYTEST, helpersAwareRequest)
    val helpers = helpersAwareRequest.preparePyCharmHelpers().helpers.first { it.localPath.endsWith("helpers") }
    execution.addEnvironmentVariable("PYCHARM_HELPERS_DIR", helpers.targetPathFun.getRelativeTargetPath("pycharm"))
    // `python -m pytest` can import from the working directory, but a script cannot.
    getPythonExecutionWorkingDir(request)?.let { appendToPythonPath(execution.envs, it, request.targetPlatform) }
    execution.addParameter("--")
    execution.parameters += super.buildPythonExecution(helpersAwareRequest).parameters
    return execution
  }

  override fun createAndAttachConsole(project: Project, processHandler: ProcessHandler, executor: Executor): ConsoleView {
    val testConsole = SMTestRunnerConnectionUtil.createConsole(PyLightPytestConsoleProperties(configuration, executor))
    val console = if (isDebug) PythonDebugLanguageConsoleView(project, pythonInterpreter, testConsole, true) else testConsole
    console.attachToProcess(processHandler)
    addTracebackFilter(project, console, processHandler)
    return console
  }
}

private class PyLightPytestConsoleProperties(
  configuration: PythonRunConfiguration,
  executor: Executor,
) : SMTRunnerConsoleProperties(configuration, "PythonPyTestRunner", executor) {
  init {
    isIdBasedTestTree = true
  }

  // A test can read the standard input, for example in `pdb`.
  override fun isEditable(): Boolean = true

  override fun getTestLocator(): SMTestLocator = PyLightPytestLocator
}

/** Finds the source of a `python<working directory>://package.module.Class.test` node in the AST, without the index. */
private object PyLightPytestLocator : SMTestLocator, DumbAware {
  override fun getLocation(protocol: String, path: String, project: Project, scope: GlobalSearchScope): List<Location<*>> {
    val workingDirectory = protocol.removeSurrounding("python<", ">")
    if (workingDirectory == protocol) return emptyList()
    val names = path.split('.')
    return runReadActionBlocking {
      val directory = LocalFileSystem.getInstance().findFileByPath(FileUtil.toSystemIndependentName(workingDirectory))
      // The names are relative to the root directory of pytest, which can be a parent of the working directory.
      val element = generateSequence(directory) { it.parent }.firstNotNullOfOrNull { findElement(project, it, names) }
      listOfNotNull(element?.let { PsiLocation(project, it) })
    }
  }

  private fun findElement(project: Project, directory: VirtualFile, names: List<String>): PsiElement? {
    val name = names.firstOrNull() ?: return null
    val otherNames = names.drop(1)
    directory.findChild(name)?.takeIf { it.isDirectory }?.let { findElement(project, it, otherNames) }?.let { return it }
    val file = directory.findChild("$name.py")?.let { PsiManager.getInstance(project).findFile(it) } as? PyAstFile ?: return null
    // An inherited test is not in its class, so the innermost element that exists is the answer.
    return otherNames.fold(file as PsiElement) { owner, child -> findDeclaration(owner, child) ?: return owner }
  }

  private fun findDeclaration(owner: PsiElement, name: String): PsiElement? =
    PsiTreeUtil.findChildrenOfAnyType(owner, PyAstFunction::class.java, PyAstClass::class.java)
      .lastOrNull { (it as PsiNamedElement).name == name && ScopeUtilCore.getScopeOwner(it) == owner }
}

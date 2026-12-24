// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.run.pytest

import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.ConfigurationFromContext
import com.intellij.execution.actions.LazyRunConfigurationProducer
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.icons.AllIcons
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.util.elementType
import com.intellij.python.community.common.PythonTechnology
import com.intellij.python.pyproject.model.evolution.findRunConfigurationPyProject
import com.intellij.util.execution.ParametersListUtil
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.ast.PyAstClass
import com.jetbrains.python.ast.PyAstFile
import com.jetbrains.python.ast.PyAstFunction
import com.jetbrains.python.ast.PyAstReferenceExpression
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtilCore
import com.jetbrains.python.run.PythonConfigurationType
import com.jetbrains.python.run.PythonRunConfiguration
import com.jetbrains.python.run.PythonRunConfigurationProducer
import org.jetbrains.annotations.ApiStatus
import kotlin.io.path.pathString

internal const val PYTEST_MODULE = "pytest"

/** The id of the configuration type of the Python tests, which needs the Python PSI and the project index. */
private const val PYTHON_TESTS_TYPE_ID = "tests"

private val FIXTURE_DECORATORS = setOf("pytest.fixture", "fixture", "pytest_asyncio.fixture")

/**
 * The run icon of a pytest test in JetBrains Focus, which does not load the test configurations of Python.
 * It shows no icon when these configurations are available, because they bring their own icons.
 */
internal class PyLightPytestLineMarkerContributor : RunLineMarkerContributor(), DumbAware {
  override fun getInfo(element: PsiElement): Info? {
    if (element.elementType != PyTokenTypes.IDENTIFIER) return null
    val test = element.parent
    val isName = when (test) {
      is PyAstFunction -> test.nameIdentifier == element
      is PyAstClass -> test.nameIdentifier == element
      else -> false
    }
    if (!isName || !isPytestElement(test) || hasPythonTestConfigurations()) return null
    return withExecutorActions(AllIcons.RunConfigurations.TestState.Run)
  }
}

/**
 * Makes an ordinary Python run configuration of the module `pytest` for a pytest file, class or function.
 * [PyLightPytestState] shows the results of this configuration as a tree.
 * It works in JetBrains Focus only, see [PyLightPytestLineMarkerContributor].
 */
internal class PyLightPytestConfigurationProducer : LazyRunConfigurationProducer<PythonRunConfiguration>(), DumbAware {
  override fun getConfigurationFactory(): ConfigurationFactory = PythonConfigurationType.getInstance().factory

  override fun setupConfigurationFromContext(
    configuration: PythonRunConfiguration,
    context: ConfigurationContext,
    sourceElement: Ref<PsiElement>,
  ): Boolean {
    val target = findTarget(context) ?: return false
    val pyProject = findRunConfigurationPyProject(context.project, target.directory)
    if (pyProject != null) {
      configuration.isUseModuleSdk = true
    }
    val workingDirectory = pyProject?.let { FileUtil.toSystemIndependentName(it.baseDir.pathString) } ?: target.directory
    configuration.isModuleMode = true
    configuration.scriptName = PYTEST_MODULE
    configuration.workingDirectory = workingDirectory
    configuration.scriptParameters = target.parameters(workingDirectory)
    configuration.name = "$PYTEST_MODULE ${target.presentableName}"
    // The source element stays the leaf: the platform prefers the deepest one, and the producer of a script keeps the leaf too.
    return true
  }

  override fun isConfigurationFromContext(configuration: PythonRunConfiguration, context: ConfigurationContext): Boolean {
    if (!configuration.isModuleMode || configuration.scriptName != PYTEST_MODULE) return false
    val target = findTarget(context) ?: return false
    return configuration.scriptParameters == target.parameters(configuration.workingDirectory)
  }

  override fun isPreferredConfiguration(self: ConfigurationFromContext?, other: ConfigurationFromContext): Boolean =
    other.isProducedBy(PythonRunConfigurationProducer::class.java)

  private fun findTarget(context: ConfigurationContext): PytestTarget? {
    if (!PythonTechnology.isEnabled(context.project) || hasPythonTestConfigurations()) return null
    return context.psiLocation?.let(::findPytestTarget)
  }
}

/** A pytest file, class or function in the file [path]. [names] go from the outer class to the test, and are empty for the whole file. */
@ApiStatus.Internal
class PytestTarget internal constructor(private val path: String, private val names: List<String>) {
  val directory: String = path.substringBeforeLast('/')

  val presentableName: String get() = nodeId(path.substringAfterLast('/'))

  /** The command line parameters that select the test, relative to [workingDirectory] when it holds the file. */
  fun parameters(workingDirectory: String?): String {
    val base = workingDirectory?.let(FileUtil::toSystemIndependentName)?.trimEnd('/')
    val file = if (base.isNullOrEmpty()) path else path.removePrefix("$base/")
    return ParametersListUtil.join(nodeId(file))
  }

  private fun nodeId(file: String): String = (listOf(file) + names).joinToString("::")
}

/** The innermost test around [element], or its whole file when no test is around it. `null` when pytest does not collect the file. */
@ApiStatus.Internal
fun findPytestTarget(element: PsiElement): PytestTarget? {
  val file = element.containingFile as? PyAstFile ?: return null
  if (!isPytestFile(file)) return null
  val path = file.virtualFile?.takeIf { it.isInLocalFileSystem }?.path ?: return null
  val test = generateSequence(element) { it.parent }.takeWhile { it !is PyAstFile }.firstOrNull(::isPytestElement)
             ?: return PytestTarget(path, emptyList())
  val names = generateSequence(test) { ScopeUtilCore.getScopeOwner(it) }
    .takeWhile { it !is PyAstFile }
    .mapNotNull { (it as? PyAstFunction)?.name ?: (it as? PyAstClass)?.name }
    .toList()
    .asReversed()
  return PytestTarget(path, names)
}

/** Whether pytest collects [element], a function or a class, by the default naming rules. */
@ApiStatus.Internal
fun isPytestElement(element: PsiElement): Boolean {
  val file = element.containingFile as? PyAstFile ?: return false
  if (!isPytestFile(file)) return false
  return when (element) {
    is PyAstFunction -> isTestFunction(element)
    is PyAstClass -> isTestClass(element)
    else -> false
  }
}

private fun isPytestFile(file: PyAstFile): Boolean = file.name.let { it.startsWith("test_") && it.endsWith(".py") || it.endsWith("_test.py") }

private fun isTestFunction(function: PyAstFunction): Boolean {
  if (function.name?.startsWith("test") != true) return false
  if (function.decoratorList?.decorators.orEmpty().any { it.qualifiedName?.toString() in FIXTURE_DECORATORS }) return false
  val owner = ScopeUtilCore.getScopeOwner(function)
  return owner is PyAstFile || owner is PyAstClass && isTestClassByName(owner)
}

private fun isTestClass(clazz: PyAstClass): Boolean =
  isTestClassByName(clazz) &&
  clazz.statementList.statements.any { it is PyAstFunction && isTestFunction(it) || it is PyAstClass && isTestClass(it) }

/** Without the resolve, a base class with the name `TestCase` is the test case of `unittest`. */
private fun isTestClassByName(clazz: PyAstClass): Boolean {
  val hasTestName = clazz.name?.startsWith("Test") == true ||
                    clazz.superClassExpressions.any { it is PyAstReferenceExpression && it.referencedName == "TestCase" }
  if (!hasTestName) return false
  val owner = ScopeUtilCore.getScopeOwner(clazz)
  return owner is PyAstFile || owner is PyAstClass && isTestClassByName(owner)
}

internal fun hasPythonTestConfigurations(): Boolean =
  ConfigurationType.CONFIGURATION_TYPE_EP.findFirstSafe { it.id == PYTHON_TESTS_TYPE_ID } != null

// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.test.env.junit5

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.execution.process.ProcessNotCreatedException
import com.intellij.openapi.diagnostic.Logger
import com.intellij.platform.eel.provider.localEel
import com.intellij.python.community.impl.conda.CondaPyTool
import com.intellij.python.community.impl.pipenv.PipEnvPyTool
import com.intellij.python.community.impl.poetry.backend.PoetryPyTool
import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments
import com.intellij.python.junit5Tests.framework.env.TestHatchDirs
import com.intellij.python.junit5Tests.framework.env.TestOnEnvironments
import com.intellij.python.junit5Tests.framework.env.testHatchExecutable
import com.intellij.python.junit5Tests.framework.resolvePythonTool
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.pytools.backend.setCustomExecutablePath
import com.intellij.python.test.env.common.PredefinedPyEnvironments
import com.intellij.python.test.env.conda.CondaPyEnvironment
import com.intellij.python.test.env.core.PyEnvironment
import com.intellij.python.test.env.core.PyEnvironmentSpec
import com.intellij.python.test.env.core.matches
import com.intellij.python.uv.backend.UvPyTool
import com.intellij.util.containers.orNull
import com.jetbrains.env.PyEnvTestSettings
import com.jetbrains.env.PyTestEnvVars
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.venvReader.VirtualEnvReader
import kotlinx.coroutines.runBlocking
import org.jetbrains.annotations.ApiStatus.Internal
import org.junit.jupiter.api.extension.ClassTemplateInvocationContext
import org.junit.jupiter.api.extension.ClassTemplateInvocationContextProvider
import org.junit.jupiter.api.extension.ExtensionConfigurationException
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.TestTemplateInvocationContext
import org.junit.jupiter.api.extension.TestTemplateInvocationContextProvider
import org.junit.platform.commons.support.AnnotationSupport
import org.junit.platform.commons.support.HierarchyTraversalMode
import java.lang.reflect.Method
import java.nio.file.Path
import java.util.stream.Stream

/**
 * Extension that initializes the Python environment of each [RunOnEnvironments] class invocation and each [TestOnEnvironments]
 * method invocation. Outside an invocation, it initializes the environment of [PyEnvTestCase.env].
 * Other extensions can retrieve the initialized environment from the extension context.
 */
@Internal
class RunOnEnvironmentsExtension : TestTemplateInvocationContextProvider, ClassTemplateInvocationContextProvider {

  companion object {
    private val LOG = Logger.getInstance(RunOnEnvironmentsExtension::class.java)
    private val checkedTools = mutableMapOf<String, MutableSet<Path>>()

    val namespace: ExtensionContext.Namespace = ExtensionContext.Namespace.create(RunOnEnvironmentsExtension::class.java)
    const val envKey = "pythonEnv"
    private const val envSpecKey = "pythonEnvSpec"

    /**
     * Gives the environment of the current [RunOnEnvironments] or [TestOnEnvironments] invocation.
     * Outside an invocation, gives the environment of [PyEnvTestCase.env], see [getOrCreatePythonEnvironment].
     */
    fun getPythonEnvironment(extensionContext: ExtensionContext): PyEnvironment {
      return extensionContext.getStore(namespace).get(envKey, PyEnvironment::class.java)
             ?: getOrCreatePythonEnvironment(extensionContext)
    }

    /**
     * Gives the specification of the environment that [getPythonEnvironment] gives.
     *
     * @throws IllegalStateException if another extension stored the environment without its specification
     */
    fun getPythonEnvironmentSpec(extensionContext: ExtensionContext): PyEnvironmentSpec<*> {
      val store = extensionContext.getStore(namespace)
      return store.get(envSpecKey, PyEnvironmentSpec::class.java)
             ?: getPythonEnvironment(extensionContext).let { store.get(envSpecKey, PyEnvironmentSpec::class.java) }
             ?: throw IllegalStateException("The Python environment of ${extensionContext.displayName} has no specification. " +
                                            "Use @PyEnvTestCase, @RunOnEnvironments or @TestOnEnvironments.")
    }

    /**
     * Creates the environment of [PyEnvTestCase.env] once for [extensionContext].
     *
     * @throws IllegalStateException if the test method has [TestOnEnvironments], or if the context is the context of a class
     *         with a [TestOnEnvironments] method. Only the context of an invocation knows its environment.
     */
    fun getOrCreatePythonEnvironment(extensionContext: ExtensionContext): PyEnvironment {
      checkNoEnvironmentTemplateMethod(extensionContext)
      val annotation = findPyEnvTestCaseAnnotation(extensionContext)
                       ?: throw IllegalStateException("Python environment not initialized. Make sure @PyEnvTestCase is present.")
      return getOrCreatePythonEnvironment(extensionContext, annotation.env.spec)
    }

    private fun checkNoEnvironmentTemplateMethod(context: ExtensionContext) {
      val testMethod = context.testMethod.orNull()
      if (testMethod != null) {
        check(!AnnotationSupport.isAnnotated(testMethod, TestOnEnvironments::class.java)) {
          "${testMethod.declaringClass.name}.${testMethod.name} has @TestOnEnvironments, but its context has no Python environment."
        }
        return
      }
      val testClass = context.testClass.orNull() ?: return
      val templateMethods = findEnvironmentTemplateMethods(testClass)
      check(templateMethods.isEmpty()) {
        "A class-level fixture or callback of ${testClass.name} asks for the Python environment of @PyEnvTestCase, " +
        "but ${templateMethods.joinToString { it.name }} has @TestOnEnvironments. " +
        "Only the context of an invocation knows its environment. " +
        "Use an instance fixture, or give the fixture an explicit environment, for example pyInterpreterFixture(env)."
      }
    }

    private fun findEnvironmentTemplateMethods(testClass: Class<*>): List<Method> =
      AnnotationSupport.findAnnotatedMethods(testClass, TestOnEnvironments::class.java, HierarchyTraversalMode.TOP_DOWN)

    private fun selectEnvironments(envs: Array<out PredefinedPyEnvironments>, owner: String): List<PredefinedPyEnvironments> {
      val pythonVersion = PyEnvTestSettings.fromEnvVariables().pythonVersion ?: return envs.toList()
      val (selected, skipped) = envs.partition { it.spec.pythonVersion.matches(pythonVersion) }
      if (skipped.isNotEmpty()) {
        LOG.info("${PyTestEnvVars.PYCHARM_PY_VERSION}=$pythonVersion skips $skipped for $owner")
      }
      return selected
    }

    private fun isPythonVersionFilterSet(): Boolean = PyEnvTestSettings.fromEnvVariables().pythonVersion != null

    private fun findPyEnvTestCaseAnnotation(context: ExtensionContext): PyEnvTestCase? =
      context.testMethod.flatMap {
        AnnotationSupport.findAnnotation(context.requiredTestMethod, PyEnvTestCase::class.java)
      }.or {
        AnnotationSupport.findAnnotation(context.requiredTestClass, PyEnvTestCase::class.java)
      }.orNull()

    private fun getOrCreatePythonEnvironment(context: ExtensionContext, spec: PyEnvironmentSpec<*>): PyEnvironment {
      val store = context.getStore(namespace)
      return store.computeIfAbsent(envKey, {
        store.put(envSpecKey, spec)
        createPythonEnvironment(context, spec)
      }, PyEnvironment::class.java)
    }

    private fun createPythonEnvironment(context: ExtensionContext, envSpec: PyEnvironmentSpec<*>): PyEnvironment {
      val factory = getOrCreatePyEnvironmentFactory(context)
      val env = runBlocking {
        factory.createEnvironment(envSpec)
      }

      // Configure poetry, pipenv, hatch, uv, and conda.
      // Only detect tool paths from this environment if not already configured
      // by other extensions (e.g. @RequiresPoetry), to avoid overwriting a valid
      // path with a potentially broken one from an environment that doesn't ship the tool.
      val pythonBinary = env.pythonPath
      checkAndGetToolPath(pythonBinary, "poetry", false)?.let { PoetryPyTool.getInstance().setCustomExecutablePath(localEel.descriptor, Path.of(it)) }
      checkAndGetToolPath(pythonBinary, "pipenv", false)?.let { PipEnvPyTool.getInstance().setCustomExecutablePath(localEel.descriptor, Path.of(it)) }
      // Hatch keeps its data, its cache and its config in the folders of the test run, see [TestHatchDirs].
      checkAndGetToolPath(pythonBinary, "hatch", false)?.let { hatch ->
        PyTool.EP_NAME.extensionList.firstOrNull { it.fusId.value == "hatch" }
          ?.setCustomExecutablePath(localEel.descriptor, testHatchExecutable(Path.of(hatch)))
      }

      val uv = VirtualEnvReader().resolvePythonHomeFromPythonBinary(pythonBinary).resolvePythonTool("uv")
      UvPyTool.getInstance().setCustomExecutablePath(localEel.descriptor, uv)

      // Detection does not search the directory of the test conda, so the environment of a conda SDK would get no conda.
      (env.unwrap<PyEnvironment>() as? CondaPyEnvironment)?.let {
        CondaPyTool.getInstance().setCustomExecutablePath(localEel.descriptor, it.condaExecutable)
      }

      return env
    }

    private fun checkAndGetToolPath(env: PythonBinary, toolName: String, toThrow: Boolean): String? {
      val tool = VirtualEnvReader().resolvePythonHomeFromPythonBinary(env).resolvePythonTool(toolName)
      if (checkedTools[toolName]?.contains(tool) != true) {
        val output = try {
          CapturingProcessHandler(GeneralCommandLine(tool.toString(), "--version")).runProcess(60_000, true)
        }
        catch (e: ProcessNotCreatedException) {
          val message = "Tool ${toolName} not found at $tool. Make sure it's installed in the Python environment."
          if (toThrow) {
            throw AssertionError(message, e)
          }
          else {
            LOG.warn(message)
            return null
          }
        }
        assert(output.exitCode == 0) { "$tool seems to be broken, output: $output. For Windows check `fix_path.cmd`" }
        LOG.info("${toolName} found at $tool")
        checkedTools.compute(toolName) { _, v -> (v ?: mutableSetOf()).also { it.add(tool) } }
      }

      return tool.toString()
    }

  }

  override fun supportsTestTemplate(context: ExtensionContext): Boolean {
    return AnnotationSupport.isAnnotated(context.requiredTestMethod, TestOnEnvironments::class.java)
  }

  override fun mayReturnZeroTestTemplateInvocationContexts(context: ExtensionContext): Boolean = isPythonVersionFilterSet()

  override fun provideTestTemplateInvocationContexts(context: ExtensionContext): Stream<TestTemplateInvocationContext> {
    val testMethod = context.requiredTestMethod
    val testClass = context.requiredTestClass
    val owner = "${testClass.name}.${testMethod.name}"
    if (AnnotationSupport.isAnnotated(testClass, RunOnEnvironments::class.java)) {
      throw ExtensionConfigurationException("$owner has @TestOnEnvironments, but ${testClass.name} has @RunOnEnvironments. Use only one of them.")
    }
    if (!AnnotationSupport.isAnnotated(testClass, PyEnvTestCase::class.java)) {
      throw ExtensionConfigurationException("$owner has @TestOnEnvironments, but ${testClass.name} has no @PyEnvTestCase.")
    }
    val annotation = AnnotationSupport.findAnnotation(testMethod, TestOnEnvironments::class.java).orElseThrow()
    if (annotation.envs.isEmpty()) {
      throw ExtensionConfigurationException("@TestOnEnvironments of $owner has no environment.")
    }
    return selectEnvironments(annotation.envs, owner).map<_, TestTemplateInvocationContext> { env ->
      object : TestTemplateInvocationContext {
        override fun getDisplayName(invocationIndex: Int): String {
          return "Python ${env.spec.pythonVersion}"
        }

        override fun prepareInvocation(context: ExtensionContext) {
          // `put`, not `computeIfAbsent`: the latter also reads the store of the class context.
          val store = context.getStore(namespace)
          store.put(envSpecKey, env.spec)
          store.put(envKey, createPythonEnvironment(context, env.spec))
        }
      }
    }.stream()
  }

  override fun supportsClassTemplate(context: ExtensionContext): Boolean {
    val annotation = AnnotationSupport.findAnnotation(context.requiredTestClass, RunOnEnvironments::class.java).orNull()
    return annotation != null
  }

  override fun mayReturnZeroClassTemplateInvocationContexts(context: ExtensionContext): Boolean = isPythonVersionFilterSet()

  override fun provideClassTemplateInvocationContexts(context: ExtensionContext): Stream<out ClassTemplateInvocationContext> {
    val testClass = context.requiredTestClass
    val templateMethods = findEnvironmentTemplateMethods(testClass)
    if (templateMethods.isNotEmpty()) {
      throw ExtensionConfigurationException(
        "${testClass.name} has @RunOnEnvironments, but ${templateMethods.joinToString { it.name }} has @TestOnEnvironments. Use only one of them."
      )
    }
    val annotation = AnnotationSupport.findAnnotation(testClass, RunOnEnvironments::class.java).orElseThrow()
    return selectEnvironments(annotation.envs, testClass.name).map<_, ClassTemplateInvocationContext> { env ->
      object : ClassTemplateInvocationContext {
        override fun getDisplayName(invocationIndex: Int): String {
          return "Python ${env.spec.pythonVersion}"
        }

        override fun prepareInvocation(context: ExtensionContext) {
          getOrCreatePythonEnvironment(context, env.spec)
        }
      }
    }.stream()
  }
}

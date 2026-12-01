// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env

import com.intellij.openapi.project.Project
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.removeTestInterpreter
import com.intellij.python.test.env.core.PyEnvironment
import com.intellij.python.test.env.core.PyEnvironmentFactory
import com.intellij.python.test.env.core.PyEnvironmentSpec
import com.intellij.util.text.SemVer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Gets the environment of [spec] from [provideEnvironment] when the interpreter is prepared.
 */
private class ProviderTestEnvironment(
  private val spec: PyEnvironmentSpec<*>,
  private val tags: Set<String>,
  private val provideEnvironment: suspend () -> PyEnvironment,
) : PyTestEnvironment {
  constructor(factory: PyEnvironmentFactory, spec: PyEnvironmentSpec<*>, tags: Set<String>) :
    this(spec, tags, { factory.createEnvironment(spec) })

  private var environment: PyEnvironment? = null

  override fun getPythonVersion(): SemVer {
    return spec.pythonVersion
  }

  override fun getDescription(): String {
    return "provider: " + spec.javaClass.getSimpleName() + " (Python " + spec.pythonVersion + ")"
  }

  override fun getTags(): Set<String> {
    return tags
  }

  // This old environment has no PyProject: it adds its interpreter to the registry itself, owned by the env dir.
  override fun prepareInterpreter(project: Project): PythonInterpreter = runBlocking(Dispatchers.IO) {
    provideEnvironment().prepareInterpreter(project)
  }

  override fun removeInterpreter(project: Project, interpreter: PythonInterpreter): Unit = runBlocking(Dispatchers.IO) {
    PythonInterpreterRegistry.getInstance(project).removeTestInterpreter(interpreter)
  }

  override fun close() {
    environment?.close()
  }
}

/**
 * Wraps [environment], which [spec] describes and the JUnit 5 env framework created. The caller owns [environment]:
 * [PyTestEnvironment.close] does not close it.
 */
internal fun existingPyTestEnvironment(environment: PyEnvironment, spec: PyEnvironmentSpec<*>): PyTestEnvironment =
  ProviderTestEnvironment(spec, emptySet()) { environment }

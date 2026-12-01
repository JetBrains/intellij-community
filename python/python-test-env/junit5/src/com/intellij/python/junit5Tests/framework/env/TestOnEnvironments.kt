// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.framework.env

import com.intellij.python.test.env.common.PredefinedPyEnvironments
import com.intellij.python.test.env.junit5.RunOnEnvironmentsExtension
import org.junit.jupiter.api.TestTemplate
import org.junit.jupiter.api.extension.ExtendWith

/**
 * Runs the test method once for each environment of [envs]. Each run is one invocation of a [TestTemplate].
 *
 * The test class must have [PyEnvTestCase]. [PythonBinaryPath], [pyInterpreterFixture], [pyEnvironmentFixture] and the other
 * environment fixtures of an instance give the environment of the current invocation.
 * A fixture in a companion object has no invocation, so it fails when it asks for the environment.
 * Give such a fixture an explicit environment, for example `pyInterpreterFixture(env)`.
 *
 * A class with [RunOnEnvironments] cannot have a method with this annotation.
 * A method of the class without this annotation runs on [PyEnvTestCase.env].
 *
 * Set the environment variable `PYCHARM_PY_VERSION` (for example `3.13`) to keep only the environments of that Python version.
 * A method then can have no invocation.
 *
 * Put the annotation on another annotation to name a shared list of environments:
 * ```kotlin
 * @TestOnEnvironments(PredefinedPyEnvironments.VENV_3_9, PredefinedPyEnvironments.VENV_3_12)
 * annotation class OnPytestEnvironments
 *
 * @PyEnvTestCase
 * class MyTest {
 *   @OnPytestEnvironments
 *   fun test(@PythonBinaryPath python: PythonBinary) { ... }
 * }
 * ```
 */
@TestTemplate
@ExtendWith(RunOnEnvironmentsExtension::class)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.ANNOTATION_CLASS)
annotation class TestOnEnvironments(vararg val envs: PredefinedPyEnvironments)

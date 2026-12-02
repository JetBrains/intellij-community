// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.framework.env

import com.intellij.python.test.env.junit5.PyEnvConfigurationCondition
import org.junit.jupiter.api.extension.ExtendWith

/**
 * Disables the test class under TeamCity when the run is not the env test configuration.
 * The env test configuration sets the environment variable `PYCHARM_ENV` or the system property `pycharm.env`.
 * Outside TeamCity, the class runs.
 *
 * Use it on the env tests that only the env test configuration runs, for example the tests with `pyTaskRunnerFixture()`.
 * The condition stops all invocations of [RunOnEnvironments] and [TestOnEnvironments] before an environment is created.
 *
 * Do not put it on [PyEnvTestCase]: the JUnit 5 env builds do not set `PYCHARM_ENV`.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ExtendWith(PyEnvConfigurationCondition::class)
annotation class RequiresPyEnvConfiguration

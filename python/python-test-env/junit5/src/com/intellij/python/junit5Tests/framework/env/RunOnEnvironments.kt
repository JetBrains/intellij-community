package com.intellij.python.junit5Tests.framework.env

import com.intellij.python.test.env.common.PredefinedPyEnvironments
import com.intellij.python.test.env.junit5.RunOnEnvironmentsExtension
import org.junit.jupiter.api.ClassTemplate
import org.junit.jupiter.api.extension.ClassTemplateInvocationLifecycleMethod
import org.junit.jupiter.api.extension.ExtendWith

/**
 * Runs the whole test class once for each environment of [envs]. Each run is one invocation of a [ClassTemplate].
 *
 * Set the environment variable `PYCHARM_PY_VERSION` (for example `3.13`) to keep only the environments of that Python version.
 * The class then can have no invocation.
 *
 * To give different environments to different methods, use [TestOnEnvironments] instead. A class cannot have both.
 */
@PyEnvTestCase
@ClassTemplate
@ClassTemplateInvocationLifecycleMethod(classTemplateAnnotation = PyEnvTestCase::class, lifecycleMethodAnnotation = BeforeRunOnEnvironmentInvocation::class)
@ExtendWith(
  RunOnEnvironmentsExtension::class,
)
@Target(AnnotationTarget.CLASS)
annotation class RunOnEnvironments(vararg val envs: PredefinedPyEnvironments = [PredefinedPyEnvironments.VENV_3_12])

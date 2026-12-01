// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.test.env.junit5

import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration
import com.jetbrains.env.PyEnvTestSettings
import org.jetbrains.annotations.ApiStatus.Internal
import org.junit.jupiter.api.extension.ConditionEvaluationResult
import org.junit.jupiter.api.extension.ExecutionCondition
import org.junit.jupiter.api.extension.ExtensionContext

/** The condition of [RequiresPyEnvConfiguration]. */
@Internal
class PyEnvConfigurationCondition : ExecutionCondition {
  override fun evaluateExecutionCondition(context: ExtensionContext): ConditionEvaluationResult {
    val settings = PyEnvTestSettings.fromEnvVariables()
    return if (settings.isUnderTeamCity && !settings.isEnvConfiguration) {
      ConditionEvaluationResult.disabled("Under TeamCity, but not in the env test configuration (PYCHARM_ENV or -Dpycharm.env)")
    }
    else {
      ConditionEvaluationResult.enabled("Not under TeamCity, or in the env test configuration")
    }
  }
}

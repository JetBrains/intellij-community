package com.intellij.lambda.testFramework.junit

import org.junit.jupiter.api.extension.ConditionEvaluationResult
import org.junit.jupiter.api.extension.ExecutionCondition
import org.junit.jupiter.api.extension.ExtensionContext
import kotlin.jvm.optionals.getOrNull

/**
 * Skips a test method in a class-template invocation whose mode the [RunInMonolithAndSplitMode] of the method does not name.
 *
 * JUnit does not call `beforeEach` of a skipped method, so an invocation with only skipped methods starts no IDE.
 *
 * Fails the method when its class has no [RunInMonolithAndSplitMode]. JUnit creates class-template invocations only from
 * an annotation on the class, so such a method has no mode.
 */
class MonolithAndSplitModeMethodCondition : ExecutionCondition {
  override fun evaluateExecutionCondition(context: ExtensionContext): ConditionEvaluationResult {
    val method = context.testMethod.getOrNull() ?: return ConditionEvaluationResult.enabled("Not a test method")
    val methodModes = getMethodModesToRun(method) ?: return ConditionEvaluationResult.enabled("The method runs in every mode of its class")
    val mode = getCurrentRunModeOrNull(context) ?: error(
      "The method '${method.name}' has @${RunInMonolithAndSplitMode::class.simpleName}, " +
      "but its class ${context.requiredTestClass.name} does not. Add @${RunInMonolithAndSplitMode::class.simpleName} to the class."
    )
    return if (mode in methodModes) {
      ConditionEvaluationResult.enabled("The method runs in $mode")
    }
    else {
      ConditionEvaluationResult.disabled("The method runs only in $methodModes")
    }
  }
}

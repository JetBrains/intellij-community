package com.intellij.tools.ide.metrics.benchmark

import com.intellij.codeowners.runtime.resolver.TestClassCodeOwnerResolverImpl
import com.intellij.openapi.diagnostic.fileLogger
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting

private val LOG = fileLogger()

private object CodeOwners {
  val resolver: TestClassCodeOwnerResolverImpl? = runCatching { TestClassCodeOwnerResolverImpl() }
    .onFailure { if (it !is NoClassDefFoundError) LOG.warn(it) }
    .getOrNull()
}

/**
 * Returns the code owner group of the test class [classFqn], or `null` when it is unknown.
 * The published Maven artifacts hold no code owner module, so outside the monorepo the resolver class is absent.
 * The function then returns `null` and throws nothing.
 */
private fun codeOwnerGroupName(classFqn: String): String? =
  runCatching { CodeOwners.resolver?.getOwnerGroupName(classFqn) }.getOrNull()

internal fun benchmarkOwnerGroupName(runningTestClass: Class<*>?, declaringTestClass: Class<*>?, uniqueTestName: String): String? =
  benchmarkOwnerGroupName(runningTestClass, declaringTestClass, uniqueTestName, ::codeOwnerGroupName)

/**
 * Returns the owner of the first class that has one: the running class, the declaring class,
 * then the class that [uniqueTestName] starts with.
 */
@ApiStatus.Internal
@VisibleForTesting
fun benchmarkOwnerGroupName(
  runningTestClass: Class<*>?,
  declaringTestClass: Class<*>?,
  uniqueTestName: String,
  ownerOfClass: (classFqn: String) -> String?,
): String? {
  for (testClass in listOfNotNull(runningTestClass, declaringTestClass)) {
    ownerOfClass(testClass.name)?.let { return it }
  }
  return classNameCandidates(uniqueTestName).firstNotNullOfOrNull(ownerOfClass)
}

/**
 * Returns each prefix of [uniqueTestName] that ends before a dot, the longest first.
 * The name is `<class FQN>.<method>` with an optional suffix, and the method and the suffix can contain dots.
 */
private fun classNameCandidates(uniqueTestName: String): Sequence<String> =
  generateSequence(uniqueTestName.lastIndexOf('.')) { end -> uniqueTestName.lastIndexOf('.', end - 1) }
    .takeWhile { end -> end > 0 }
    .map { end -> uniqueTestName.substring(0, end) }

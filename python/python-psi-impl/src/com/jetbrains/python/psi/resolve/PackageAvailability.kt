// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.resolve

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiElement
import com.intellij.psi.util.CachedValue
import com.intellij.python.sdk.backend.PythonInterpreter
import org.jetbrains.annotations.ApiStatus
import java.util.concurrent.ConcurrentMap

/**
 * Specification for checking package availability in a Python environment.
 *
 * Uses a combined strategy:
 * 1. First checks the package manager cache (fast, non-blocking)
 * 2. Falls back to PSI resolution on disk (cached)
 *
 * Create instances as constants and pass them to [isPackageAvailable] or [mayHavePackage]:
 * ```kotlin
 * private val PYTEST_SPEC = PackageAvailabilitySpec("pytest", "pytest.fixture")
 *
 * fun isPytestInstalled(module: Module) = isPackageAvailable(module, PYTEST_SPEC)
 * ```
 *
 * Each instance creates its own cache keys. The file, the module or the project stores each cached answer under the
 * keys of the instance. An instance that a caller creates at each call never finds its cached answer. So each call
 * computes the answer again and stores one more cached value.
 *
 * Multiple FQNs can be provided for packages that expose symbols at different paths across versions:
 * ```kotlin
 * private val BLACK_SPEC = PackageAvailabilitySpec("black", "black.Mode", "black.mode.Mode")
 * ```
 *
 * @param packageName the package name as it appears in pip/package manager (e.g., "pytest", "Django", "djangorestframework")
 * @param fqns the fully-qualified names to resolve for PSI fallback (e.g., "pytest.fixture", "django.conf.settings").
 *             Resolution succeeds if any of the FQNs resolves.
 */
@ApiStatus.Internal
class PackageAvailabilitySpec(
  val packageName: String,
  vararg fqns: String,
) {
  val fqns: List<String> = fqns.toList()

  @ApiStatus.Internal
  val cacheKey: Key<CachedValue<Boolean>> = Key.create("$PREFIX$packageName:${fqns.joinToString(",")}")

  /** The key of the project-level cache that holds the answer for each interpreter. */
  @ApiStatus.Internal
  val interpreterCacheKey: Key<CachedValue<ConcurrentMap<PythonInterpreter, Boolean>>> =
    Key.create("$PREFIX$packageName:${fqns.joinToString(",")}:interpreters")

  /** The key of the cache of a file that holds the answer of [mayHavePackage]. */
  @ApiStatus.Internal
  val mayHavePackageCacheKey: Key<CachedValue<Boolean>> = Key.create("$PREFIX$packageName:${fqns.joinToString(",")}:mayHavePackage")

  internal companion object {
    @ApiStatus.Internal
    const val PREFIX = "isPackageAvailable:"
  }
}

/**
 * Checks if a package is available in the module's Python environment.
 *
 * Uses a combined strategy:
 * 1. First checks package manager cache (fast)
 * 2. Falls back to PSI resolution if not found in package manager
 *
 * @param spec the package availability specification
 * @return true if the package is available, false otherwise
 */
@ApiStatus.Internal
fun isPackageAvailable(module: Module, spec: PackageAvailabilitySpec): Boolean {
  return PackageAvailabilityService.getInstance().isPackageAvailable(module, spec)
}

/**
 * Checks if a package is available in the environment of [interpreter].
 *
 * Uses a combined strategy:
 * 1. First checks package manager cache (fast)
 * 2. Falls back to PSI resolution if not found in package manager
 *
 * @param spec the package availability specification
 * @return true if the package is available, false otherwise
 */
@ApiStatus.Internal
fun isPackageAvailable(project: Project, interpreter: PythonInterpreter, spec: PackageAvailabilitySpec): Boolean {
  return PackageAvailabilityService.getInstance().isPackageAvailable(project, interpreter, spec)
}

/** See [PackageAvailabilityService.mayHavePackage]. */
@ApiStatus.Internal
fun mayHavePackage(anchor: PsiElement, spec: PackageAvailabilitySpec): Boolean {
  return PackageAvailabilityService.getInstance().mayHavePackage(anchor, spec)
}

/**
 * Service for checking package availability in Python environments.
 *
 * Uses a combined strategy:
 * 1. First checks package manager cache (fast, non-blocking)
 * 2. Falls back to PSI resolution on disk (cached)
 *
 * This service is implemented in a higher-level module (python.community.impl) that has access
 * to [com.jetbrains.python.packaging.management.PythonPackageManager].
 */
@ApiStatus.Internal
interface PackageAvailabilityService {
  /**
   * Checks if a package is available in the module's Python environment.
   */
  fun isPackageAvailable(module: Module, spec: PackageAvailabilitySpec): Boolean

  /**
   * Checks if a package is available in the environment of [interpreter].
   */
  fun isPackageAvailable(project: Project, interpreter: PythonInterpreter, spec: PackageAvailabilitySpec): Boolean

  /**
   * The version of the package [packageName] that the package manager lists as installed in [interpreter], or `null`
   * when it lists no such package. It reads the last list and does not wait, so code insight can call it.
   */
  fun installedPackageVersion(project: Project, interpreter: PythonInterpreter, packageName: String): String?

  /**
   * `false` only when the environment of the file of [anchor] is known and does not have the package of [spec]. The
   * environment is the one that resolves the names of the file. For a code fragment, it is the one of its context file.
   * A provider can skip its work on `false` when each of its results needs a name of [spec] to resolve.
   *
   * The answer is `true` in these cases:
   * - The file has no interpreter.
   * - The package manager of the interpreter lists [PackageAvailabilitySpec.packageName].
   * - One of [PackageAvailabilitySpec.fqns] resolves from the file.
   *
   * A stub, a source in the project and an added path count, because resolve sees them too.
   *
   * This is not [isPackageAvailable] for a file. [isPackageAvailable] is `false` without an interpreter, and its
   * resolve counts only a `.py` file in a library.
   *
   * It does not wait. The file keeps the answer until the roots, the files in them or the package lists change.
   */
  fun mayHavePackage(anchor: PsiElement, spec: PackageAvailabilitySpec): Boolean

  companion object {
    @JvmStatic
    fun getInstance(): PackageAvailabilityService = ApplicationManager.getApplication().getService(PackageAvailabilityService::class.java)
  }
}

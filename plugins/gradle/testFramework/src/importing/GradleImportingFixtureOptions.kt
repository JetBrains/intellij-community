// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.testFramework.importing

import com.intellij.openapi.externalSystem.importing.ImportSpec
import org.gradle.util.GradleVersion
import java.util.function.Consumer
import java.util.function.Function
import java.util.function.Predicate
import java.util.function.UnaryOperator

/**
 * The hooks of [gradleImportingFixture].
 * Each property replaces one overridable member of the JUnit 4 `GradleImportingTestCase`.
 * The default value of each property gives the behavior of the JUnit 4 base.
 *
 * A test sets the properties in the `configure` callback of [gradleImportingFixture]:
 * ```
 * private val importing by gradleImportingFixture(gradleVersion) {
 *   it.isWarningsAllowed = Predicate { true }
 *   it.injectRepo = GradleImportingFixtureOptions.NO_REPOSITORY_PATCH
 * }
 * ```
 *
 * The setup reads [beforeSetUp], [assumeGradleVersion], [useDirectoryBasedStorageFormat], [gradleVmOptions],
 * [installGradleJvmConfigurator], [configureJdkTable] and [requireJdkHome] once.
 * Set them in the `configure` callback.
 * The setup and each import read [isWarningsAllowed].
 * Each import reads [injectRepo], [configTransformer] and [importSpec] again.
 * A dependent fixture can change these three in its initializer through [GradleImportingTestFixture.options].
 */
class GradleImportingFixtureOptions {

  /**
   * The Java method name of the test, or an empty string.
   * [gradleImportingFixture] sets it before the `configure` callback runs, so a hook can depend on the test.
   * It replaces a JUnit 4 override that read `getName()`.
   */
  var methodName: String = ""
    internal set

  /**
   * Runs first, before the version check and before the project exists.
   * It replaces the code that a JUnit 4 subclass ran in `setUp` before `super.setUp()`, for example an assumption.
   */
  var beforeSetUp: Runnable = Runnable { }

  /**
   * Replaces `assumeGradleVersion`. The argument is the Gradle version of the test.
   * The value `null` keeps the JUnit 4 check: the [com.intellij.gradle.testFramework.annotations.TargetVersions] filter
   * and the `FIRST_LAST` boundary filter.
   * Use [NO_VERSION_CHECK] for a class that overrode `assumeGradleVersion()` with an empty body.
   */
  var assumeGradleVersion: Consumer<String>? = null

  /** Replaces `getExternalSystemConfigFileName()`: the file name of the root build script that `createProjectConfig` writes. */
  var externalSystemConfigFileName: String = "build.gradle"

  /** Replaces `useDirectoryBasedStorageFormat`. */
  var useDirectoryBasedStorageFormat: Boolean = false

  /** Replaces `isWarningsAllowed`. The argument is the Gradle version of the test. */
  var isWarningsAllowed: Predicate<GradleVersion> = Predicate { false }

  /**
   * Adds Gradle VM options after the options of the JUnit 4 `configureGradleVmOptions`.
   * It replaces an override of `configureGradleVmOptions` that called `super` first.
   */
  var gradleVmOptions: Consumer<MutableSet<String>> = Consumer { }

  /**
   * Replaces `injectRepo`. The value `null` keeps the JUnit 4 Maven repository patch.
   * [GradleImportingTestFixture.importProject] applies it only on TeamCity, as the JUnit 4 base did.
   */
  var injectRepo: UnaryOperator<String>? = null

  /**
   * Changes the build script of `importProject(String)` before the repository patch.
   * It replaces an override of `importProject(String)` that changed the script and called `super`.
   */
  var configTransformer: UnaryOperator<String> = UnaryOperator.identity()

  /**
   * Changes the import spec after the JUnit 4 `createImportSpec` (the progress mode and `--stacktrace`).
   * It replaces an override of `createImportSpec` that started from `super.createImportSpec()`.
   */
  var importSpec: UnaryOperator<ImportSpec> = UnaryOperator.identity()

  /**
   * Replaces `handleImportFailure`. The value `null` keeps the JUnit 4 handler:
   * a Gradle download failure aborts the test, and each other failure fails it.
   * The test can also change [GradleImportingTestFixture.importFailureHandler] later.
   */
  var importFailureHandler: GradleImportFailureHandler? = null

  /** Replaces `installGradleJvmConfigurator`. The value false installs no configurator. */
  var installGradleJvmConfigurator: Boolean = true

  /** Replaces `configureJdkTable`. The value `null` keeps the JUnit 4 JDK table with the single "Gradle JDK". */
  var configureJdkTable: Consumer<GradleImportingTestFixture>? = null

  /** Replaces `requireJdkHome()`. The value `null` keeps the JUnit 4 JDK choice. */
  var requireJdkHome: Function<GradleImportingTestFixture, String>? = null

  companion object {
    /** The value of [assumeGradleVersion] for a class that runs on each version of its list. */
    @JvmField
    val NO_VERSION_CHECK: Consumer<String> = Consumer { }

    /** The value of [injectRepo] for a class that does not patch the build script. */
    @JvmField
    val NO_REPOSITORY_PATCH: UnaryOperator<String> = UnaryOperator.identity()
  }
}

/**
 * Handles a failed import of [GradleImportingTestFixture].
 * [GradleImportingTestFixture.defaultImportFailureHandler] is the JUnit 4 `handleImportFailure`.
 */
fun interface GradleImportFailureHandler {
  fun handleImportFailure(fixture: GradleImportingTestFixture, errorMessage: String, errorDetails: String?)
}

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
 * Each property changes one step of the setup or of an import.
 * The default value of each property gives the standard behavior of the fixture.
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
   */
  var methodName: String = ""
    internal set

  /**
   * Runs first, before the version check and before the project exists.
   * Use it for a check that must run before the setup, for example an assumption.
   */
  var beforeSetUp: Runnable = Runnable { }

  /**
   * Checks the Gradle version of the test before the setup. The argument is the Gradle version of the test.
   * The value `null` applies the default check: the [com.intellij.gradle.testFramework.annotations.TargetVersions] filter
   * and the `FIRST_LAST` boundary filter.
   * Use [NO_VERSION_CHECK] to run the test on each Gradle version.
   */
  var assumeGradleVersion: Consumer<String>? = null

  /** The file name of the root build script that `createProjectConfig` writes. */
  var externalSystemConfigFileName: String = "build.gradle"

  /** When true, the test project uses the directory-based storage format. */
  var useDirectoryBasedStorageFormat: Boolean = false

  /**
   * Returns true when the Gradle warnings do not fail the test. The argument is the Gradle version of the test.
   * When it returns false, Gradle 7.0 or higher runs with `-Dorg.gradle.warning.mode=fail`, and a deprecation warning fails the import.
   */
  var isWarningsAllowed: Predicate<GradleVersion> = Predicate { false }

  /**
   * Adds Gradle VM options after the default options of the fixture.
   * The default options contain `-Dorg.gradle.warning.mode=fail` when [isWarningsAllowed] is false on Gradle 7.0 or higher.
   */
  var gradleVmOptions: Consumer<MutableSet<String>> = Consumer { }

  /**
   * Changes the build script before an import. The value `null` adds the Maven repository of
   * [GradleImportingTestFixture.injectMavenRepository]. [GradleImportingTestFixture.importProject] applies it only on TeamCity.
   */
  var injectRepo: UnaryOperator<String>? = null

  /**
   * Changes the build script of `importProject(String)` before the repository patch.
   */
  var configTransformer: UnaryOperator<String> = UnaryOperator.identity()

  /**
   * Changes the import spec of [GradleImportingTestFixture.createImportSpec].
   * The input spec has the modal progress mode and the `--stacktrace` argument.
   */
  var importSpec: UnaryOperator<ImportSpec> = UnaryOperator.identity()

  /**
   * Handles a failed import. The value `null` uses [GradleImportingTestFixture.DEFAULT_IMPORT_FAILURE_HANDLER]:
   * a Gradle download failure aborts the test, and each other failure fails it.
   * The test can also change [GradleImportingTestFixture.importFailureHandler] later.
   */
  var importFailureHandler: GradleImportFailureHandler? = null

  /** When true, each linked Gradle project uses the "Gradle JDK" as its Gradle JVM. The value false installs no configurator. */
  var installGradleJvmConfigurator: Boolean = true

  /** Fills the JDK table. The value `null` makes a JDK table with the single "Gradle JDK". */
  var configureJdkTable: Consumer<GradleImportingTestFixture>? = null

  /** Returns the home path of the Gradle JDK. The value `null` uses [GradleImportingTestFixture.requireDefaultJdkHome]. */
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
 * [GradleImportingTestFixture.DEFAULT_IMPORT_FAILURE_HANDLER] is the default handler.
 */
fun interface GradleImportFailureHandler {
  fun handleImportFailure(fixture: GradleImportingTestFixture, errorMessage: String, errorDetails: String?)
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleImportingFixtures")

package com.intellij.gradle.testFramework.importing

import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.containers.orNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import java.util.function.Consumer

/**
 * Creates the JUnit 6 form of the JUnit 4 `GradleImportingTestCase`.
 *
 * Each test gets a new heavy project, a new project root `<project base path>/project`, the "Gradle JDK" in the JDK table,
 * the Gradle wrapper of [gradleVersion], and the other setup of the JUnit 4 base, in the same order.
 * The teardown also keeps the JUnit 4 order.
 * [configure] sets the hooks, see [GradleImportingFixtureOptions].
 *
 * Use it as an instance field of a `@TestApplication` `@ParameterizedClass`:
 * ```
 * @TestApplication
 * @ParameterizedClass(name = "{index}: with Gradle-{0}")
 * @GradleImportingVersionsSource
 * class MyImportingTest(gradleVersion: String) {
 *   private val importing by gradleImportingFixture(gradleVersion)
 * }
 * ```
 * In Java, assign the field in the constructor:
 * ```
 * private final TestFixture<GradleImportingTestFixture> importing;
 *
 * public MyImportingTest(String gradleVersion) {
 *   importing = GradleImportingFixtures.gradleImportingFixture(gradleVersion);
 * }
 * ```
 */
@TestOnly
@JvmOverloads
fun gradleImportingFixture(
  gradleVersion: String,
  configure: Consumer<GradleImportingFixtureOptions> = Consumer { },
): TestFixture<GradleImportingTestFixture> = testFixture("gradleImportingFixture($gradleVersion)") { context ->
  val options = GradleImportingFixtureOptions()
  val extensionContext = context.extensionContext
  options.methodName = extensionContext.testMethod.orNull()?.name ?: ""
  configure.accept(options)
  val fixture = GradleImportingTestFixture(
    gradleVersion = gradleVersion,
    options = options,
    testClass = extensionContext.testClass.orNull(),
    testMethod = extensionContext.testMethod.orNull(),
  )
  // The JUnit 4 setup is blocking code. It ran on the test thread; here it runs on a thread for blocking work.
  withContext(Dispatchers.IO) {
    fixture.setUp()
  }
  initialized(fixture) {
    withContext(Dispatchers.IO) {
      fixture.tearDown()
    }
  }
}

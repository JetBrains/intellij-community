// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing.syncAction

/**
 * A project resolver extension for the tests. It takes its model providers from [TestProjectResolverService].
 * It replaces the nested class `GradleProjectResolverTestCase.TestProjectResolverExtension`.
 */
class TestProjectResolverExtension : AbstractTestProjectResolverExtension() {
  override val serviceClass: Class<TestProjectResolverService> = TestProjectResolverService::class.java
}

class TestProjectResolverService : AbstractTestProjectResolverService()

/**
 * A second project resolver extension for the tests of the partial sync.
 * It replaces the nested class `GradlePartialSyncTestCase.TestPartialProjectResolverExtension`.
 */
class TestPartialProjectResolverExtension : AbstractTestProjectResolverExtension() {
  override val serviceClass: Class<TestPartialProjectResolverService> = TestPartialProjectResolverService::class.java
}

class TestPartialProjectResolverService : AbstractTestProjectResolverService()

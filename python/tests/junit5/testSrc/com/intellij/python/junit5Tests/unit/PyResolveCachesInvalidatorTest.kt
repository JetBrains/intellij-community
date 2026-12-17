// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit

import com.intellij.idea.TestFor
import com.intellij.openapi.util.ModificationTracker
import com.intellij.python.junit5Tests.framework.env.pyMockInterpreterFixture
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.psi.resolve.PyResolveCachesInvalidator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Test

/**
 * [PY-94992](https://youtrack.jetbrains.com/issue/PY-94992): a project that closes while the startup activity runs
 * completes the scope of the service first. The subscription must not fail then, and must leave no listener.
 */
@TestApplication
@Subsystems.CodeInsight
@Layers.Functional
internal class PyResolveCachesInvalidatorTest {
  private val projectFixture = projectFixture()
  private val interpreterFixture = projectFixture.pyProjectFixture().pyMockInterpreterFixture(tempPathFixture())

  private fun cancelledScope(): CoroutineScope = CoroutineScope(Job().apply { cancel() })

  @Test
  @TestFor(issues = ["PY-94992"])
  fun `subscribe does not fail on a cancelled scope`() {
    val invalidator = PyResolveCachesInvalidator(projectFixture.get(), cancelledScope())

    assertThatCode { invalidator.subscribe() }.doesNotThrowAnyException()
  }

  @Test
  @TestFor(issues = ["PY-94992"])
  fun `a subscription on a cancelled scope leaves no listener`() {
    val project = projectFixture.get()
    val invalidator = PyResolveCachesInvalidator(project, cancelledScope())
    invalidator.subscribe()
    val before = invalidator.pathCacheModificationCount()

    // A live listener drops the path caches of the invalidator on each change of the packages.
    project.messageBus.syncPublisher(PythonPackageManager.PACKAGE_MANAGEMENT_TOPIC).packagesChanged(interpreterFixture.get())

    assertThat(invalidator.pathCacheModificationCount()).isEqualTo(before)
  }

  /** The sum of the trackers that the path caches of [this] invalidator depend on. */
  private fun PyResolveCachesInvalidator.pathCacheModificationCount(): Long =
    pathCacheDependencies.filterIsInstance<ModificationTracker>().sumOf { it.modificationCount }
}

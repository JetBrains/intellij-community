// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.packaging

import com.intellij.testFramework.common.timeoutRunBlocking
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.packaging.toolwindow.PyBuildResult
import com.jetbrains.python.packaging.toolwindow.PyInterpreterPackages
import com.jetbrains.python.packaging.toolwindow.PyPackagesChange
import com.jetbrains.python.packaging.toolwindow.PyPackagesContent
import com.jetbrains.python.packaging.toolwindow.PyPackagesData
import com.jetbrains.python.packaging.toolwindow.WorkspaceMemberName
import com.jetbrains.python.packaging.toolwindow.model.ModuleDependencyDisplayablePackage
import com.jetbrains.python.packaging.toolwindow.model.UndeclaredPackagesGroup
import com.jetbrains.python.packaging.toolwindow.model.WorkspaceMember
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

/**
 * The one owner of the packages of an interpreter, which the Python Packages tool window and the Dependencies tab of
 * Settings share (PY-95154). A caller that waits must see the packages of its change, and one build at a time runs.
 */
@Subsystems.Packaging
@Layers.Functional
internal class PyPackagesDataTest {
  private val builds = AtomicInteger()

  @Test
  fun `a fresh object wakes no waiter before its first build ends`(): Unit = withDataScope { scope ->
    val gate = CompletableDeferred<Unit>()
    val data = PyPackagesData.startForTest(scope, counting { gate.await(); available("six") })

    val wait = async { data.awaitCurrent() }
    delay(100)
    assertThat(wait.isCompleted).isFalse()

    gate.complete(Unit)
    assertThat(rowNames(wait.await().content)).containsExactly("six")
  }

  @Test
  fun `requests during a build give one next build`(): Unit = withDataScope { scope ->
    val firstBuildStarted = CompletableDeferred<Unit>()
    val gate = CompletableDeferred<Unit>()
    val data = PyPackagesData.startForTest(scope, counting { build ->
      if (build == 1) {
        firstBuildStarted.complete(Unit)
        gate.await()
      }
      available("six")
    })
    val first = async { data.awaitCurrent() }
    firstBuildStarted.await()

    repeat(3) { data.request(PyPackagesChange.DECLARED) }
    gate.complete(Unit)
    first.await()
    data.awaitCurrent()

    assertThat(builds.get()).isEqualTo(2)
  }

  @Test
  fun `no build runs while nothing reads the state`(): Unit = withDataScope { scope ->
    val data = PyPackagesData.startForTest(scope, counting { available("six") })

    data.request(PyPackagesChange.PACKAGES)
    delay(100)

    assertThat(builds.get()).isZero()
  }

  @Test
  fun `a merged request keeps the indicator of its change`(): Unit = withDataScope { scope ->
    val secondBuildGate = CompletableDeferred<Unit>()
    val data = PyPackagesData.startForTest(scope, counting { build ->
      if (build == 2) secondBuildGate.await()
      available("six")
    })
    data.awaitCurrent()

    data.request(PyPackagesChange.OUTDATED)
    data.request(PyPackagesChange.PACKAGES)
    data.request(PyPackagesChange.DECLARED)
    val wait = async { data.awaitCurrent() }

    assertThat(data.state.first { it.showsIndicator }.showsIndicator).isTrue()
    secondBuildGate.complete(Unit)
    assertThat(wait.await().showsIndicator).isFalse()
  }

  @Test
  fun `a failed build keeps the rows of the last build`(): Unit = withDataScope { scope ->
    val data = PyPackagesData.startForTest(scope, counting { build ->
      if (build == 2) throw IOException("the tree process could not start")
      available("six")
    })
    data.awaitCurrent()

    val failed = data.refreshAndAwait().content

    assertThat(failed).isInstanceOf(PyPackagesContent.Failed::class.java)
    assertThat(rowNames((failed as PyPackagesContent.Failed).previous!!)).containsExactly("six")
  }

  @Test
  fun `a closed object releases its waiters`(): Unit = withDataScope { scope ->
    val data = PyPackagesData.startForTest(scope, counting { CompletableDeferred<Unit>().await(); available("six") })
    val wait = async { data.awaitCurrent() }
    delay(100)

    // The dispose of the package manager cancels the scope of its object.
    scope.cancel()

    assertThat(wait.await().closed).isTrue()
  }

  @Test
  fun `a member takes only its own row, with no undeclared group`() {
    val packages = PyInterpreterPackages(
      packages = listOf(UndeclaredPackagesGroup("Not added", emptyList()), WorkspaceMember("cli", emptyList()), WorkspaceMember("web", emptyList())),
      moduleAliasNames = emptySet(),
      memberFilterApplies = true,
    )

    assertThat(packages.forMember(WorkspaceMemberName("web")).map { it.name }).containsExactly("web")
    assertThat(packages.forMember(WorkspaceMemberName("lib"))).isEmpty()
    assertThat(packages.forMember(null)).isEqualTo(packages.packages)
  }

  @Test
  fun `a tree with no members ignores the member`() {
    val packages = PyInterpreterPackages(
      packages = listOf(UndeclaredPackagesGroup("Not added", emptyList()), ModuleDependencyDisplayablePackage("lib")),
      moduleAliasNames = emptySet(),
      memberFilterApplies = false,
    )

    assertThat(packages.forMember(WorkspaceMemberName("web"))).isEqualTo(packages.packages)
  }

  private fun withDataScope(test: suspend CoroutineScope.(CoroutineScope) -> Unit): Unit = timeoutRunBlocking(10.seconds) {
    coroutineScope {
      // A child of the test, so the test waits for the worker and a worker failure goes nowhere else.
      val scope = CoroutineScope(SupervisorJob(coroutineContext.job))
      try {
        test(scope)
      }
      finally {
        scope.cancel()
      }
    }
  }

  /** A build that counts its runs, and gets the number of its run. */
  private fun counting(build: suspend (Int) -> PyBuildResult): suspend () -> PyBuildResult = { build(builds.incrementAndGet()) }

  private fun available(vararg names: String): PyBuildResult =
    PyBuildResult.Available(PyInterpreterPackages(names.map { ModuleDependencyDisplayablePackage(it) }, emptySet(), memberFilterApplies = false))

  private fun rowNames(content: PyPackagesContent): List<String> = when (content) {
    is PyPackagesContent.Ready -> content.packages.packages.map { it.name }
    PyPackagesContent.NotLoaded, is PyPackagesContent.Unavailable, is PyPackagesContent.Failed -> emptyList()
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.packaging

import com.intellij.idea.TestFor
import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase
import com.intellij.python.junit5Tests.framework.env.pyEnvironmentFixture
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.test.env.junit5.pyUvVenvFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.getOrThrow
import com.jetbrains.python.packaging.common.PythonPackageManagementListener
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.packaging.packageRequirements.PackagesUnavailableNode
import com.jetbrains.python.sdk.uv.UvMode
import kotlinx.coroutines.CompletableDeferred
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.InstanceOfAssertFactories.type
import org.junit.jupiter.api.Test
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

@PyEnvTestCase
class UvPackageManagerTest {
  private val tempPathFixture = tempPathFixture()
  private val projectFixture = projectFixture()
  private val pyProjectFixture = projectFixture.pyProjectFixture(tempPathFixture)
  private val sdkFixture = pyEnvironmentFixture().pyUvVenvFixture(pyProjectFixture = pyProjectFixture, mode = UvMode.Project)

  @Test
  fun outdatedPackageWithExtrasTest(): Unit = timeoutRunBlocking(1.minutes) {
    tempPathFixture.get().resolve("pyproject.toml").writeText("""
      [project]
      name = "repro"
      version = "0.1.0"
      requires-python = ">=3.12"
      dependencies = [
          "httpx[http2,brotli]~=0.24.0"
      ]
    """.trimIndent())

    val manager = PythonPackageManager.forPythonInterpreter(sdkFixture.get())

    val httpxOutdated = CompletableDeferred<Unit>()
    val connection = projectFixture.get().messageBus.connect()
    connection.subscribe(PythonPackageManager.PACKAGE_MANAGEMENT_TOPIC, object : PythonPackageManagementListener {
      override fun outdatedPackagesChanged(interpreter: PythonInterpreter) {
        if (manager.listOutdatedPackagesSnapshot().values.any { it.name == "httpx" }) {
          httpxOutdated.complete(Unit)
        }
      }
    })

    try {
      manager.syncLocked().getOrThrow()

      val installed = manager.listInstalledPackages()
      val httpxPkg = installed.find { it.name == "httpx" }
      assertThat(httpxPkg).describedAs("httpx should be installed").isNotNull()
      assertThat(httpxPkg!!.version).startsWith("0.24.")

      httpxOutdated.await()
      val outdated = manager.listOutdatedPackagesSnapshot()
      val pkg = outdated.values.find { it.name == "httpx" }
      assertThat(pkg).describedAs("httpx should be outdated").isNotNull()
      assertThat(pkg!!.name).isEqualTo("httpx")
      assertThat(pkg.version).isEqualTo(httpxPkg.version)
    }
    finally {
      connection.disconnect()
    }
  }

  // `uv tree --frozen` refuses a project without `uv.lock`, so the view offers the fix under the manager's name.
  @Test // junit5-skill
  @TestFor(issues = ["PY-95234"])
  fun `a project without a lock file offers Update uv lock as the fix`(): Unit = timeoutRunBlocking(1.minutes) {
    tempPathFixture.get().resolve("pyproject.toml").writeText("""
      [project]
      name = "repro"
      version = "0.1.0"
      requires-python = ">=3.12"
    """.trimIndent())

    val tree = PythonPackageManager.forPythonInterpreter(sdkFixture.get()).getPackageTree()

    assertThat(tree)
      .asInstanceOf(type(PackagesUnavailableNode::class.java))
      .extracting { it.fixCommand }
      .isEqualTo("Update uv lock")
  }
}

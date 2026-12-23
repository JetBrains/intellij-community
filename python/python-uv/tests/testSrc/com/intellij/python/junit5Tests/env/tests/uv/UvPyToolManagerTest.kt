// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.tests.uv

import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.provider.localEel
import com.intellij.python.pytools.backend.PyToolManager
import com.intellij.python.uv.backend.UvInstallMethod
import com.intellij.python.uv.backend.UvInstallQuestions
import com.intellij.python.uv.backend.UvPyToolManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.errorProcessing.PyError
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.getOrNull
import com.jetbrains.python.getOrThrow
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * The user chooses how the IDE installs uv: with the installer script of uv, so that `uv self update` works later, or
 * with pip. The script runs downloaded code, so nothing runs before the choice. After a failure of the script, the
 * IDE offers pip.
 */
@TestApplication
class UvPyToolManagerTest {
  private val fallback = CountingManager()
  private var installerRuns = 0

  @Test
  fun `the installer script runs when the user chooses it`(): Unit = timeoutRunBlocking {
    manager(Answers(method = UvInstallMethod.INSTALLER)).install(localEel)

    assertThat(installerRuns).isEqualTo(1)
    assertThat(fallback.installs).isZero()
  }

  @Test
  fun `pip installs uv when the user chooses it`(): Unit = timeoutRunBlocking {
    val installed = manager(Answers(method = UvInstallMethod.PIP)).install(localEel)

    assertThat(installed.getOrThrow()).isEqualTo(FALLBACK_UV)
    assertThat(installerRuns).isZero()
  }

  @Test
  fun `a cancel installs nothing`(): Unit = timeoutRunBlocking {
    val installed = manager(Answers(method = null)).install(localEel)

    assertThat(installed.getOrNull()).isNull()
    assertThat(installerRuns).isZero()
    assertThat(fallback.installs).isZero()
  }

  @Test
  fun `pip installs uv after a failure of the script when the user agrees`(): Unit = timeoutRunBlocking {
    val installed = manager(Answers(method = UvInstallMethod.INSTALLER, pipAfterFailure = true), installerFails = true).install(localEel)

    assertThat(installed.getOrThrow()).isEqualTo(FALLBACK_UV)
  }

  @Test
  fun `the failure of the script stays when the user refuses pip`(): Unit = timeoutRunBlocking {
    val installed = manager(Answers(method = UvInstallMethod.INSTALLER, pipAfterFailure = false), installerFails = true).install(localEel)

    assertThat(installed.getOrNull()).isNull()
    assertThat(fallback.installs).isZero()
  }

  @Test
  fun `pip is no option on a machine without it`(): Unit = timeoutRunBlocking {
    val answers = Answers(method = UvInstallMethod.INSTALLER, pipAfterFailure = true)

    manager(answers, installerFails = true, pipAvailable = false).install(localEel)

    assertThat(answers.offeredPip).isFalse()
    assertThat(answers.askedAfterFailure).isFalse()
    assertThat(fallback.installs).isZero()
  }

  private fun manager(answers: Answers, installerFails: Boolean = false, pipAvailable: Boolean = true) =
    UvPyToolManager(
      fallback = fallback,
      questions = answers,
      pipAvailable = { pipAvailable },
      runInstaller = {
        installerRuns++
        if (installerFails) PyResult.localizedError("no access to astral.sh") else PyResult.success("everything's installed!")
      },
    )

  private class Answers(private val method: UvInstallMethod?, private val pipAfterFailure: Boolean = false) : UvInstallQuestions {
    var offeredPip: Boolean? = null
    var askedAfterFailure: Boolean = false

    override suspend fun chooseMethod(machine: String, pipAvailable: Boolean): UvInstallMethod? {
      offeredPip = pipAvailable
      return method
    }

    override suspend fun pipAfterFailure(machine: String, error: PyError): Boolean {
      askedAfterFailure = true
      return pipAfterFailure
    }
  }

  private class CountingManager : PyToolManager {
    var installs: Int = 0

    override suspend fun install(eel: EelApi): PyResult<Path> {
      installs++
      return PyResult.success(FALLBACK_UV)
    }

    override suspend fun upgrade(eel: EelApi): PyResult<Path> = PyResult.success(FALLBACK_UV)
  }
}

private val FALLBACK_UV: Path = Path.of("fallback", "uv")

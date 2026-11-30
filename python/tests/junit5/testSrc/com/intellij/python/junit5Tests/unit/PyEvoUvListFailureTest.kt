// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit

import com.intellij.python.sdk.common.evolution.EvoToolActionDto
import com.intellij.python.uv.backend.UnmetUvVersion
import com.jetbrains.python.errorProcessing.MessageError
import com.jetbrains.python.uv.sdk.evolution.uvListFailureWarning
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The warning of the uv node when `uv python list` fails (PY-94489). It shows the error of uv instead of "uv listed no
 * Python interpreter". A project whose `required-version` the installed uv does not meet can update uv, but only when
 * the update reaches a version that meets the constraint. `UvRequiredVersionTest` covers how the mismatch is found.
 */
@TestApplication
internal class PyEvoUvListFailureTest {
  private val error = MessageError(
    "error: Required uv version `>=0.13.4` does not match the running version `0.12.18`. Update `uv` by running `uv self update`."
  )

  @Test
  fun `an update that meets the constraint is offered with its version`() {
    val warning = uvListFailureWarning(error, UnmetUvVersion(">=0.13.4", installed = "0.12.18", updateTarget = "0.13.5"))

    assertThat(warning.message)
      .describedAs("the user reads why uv lists nothing")
      .contains("Required uv version `>=0.13.4`")
    assertThat(warning.toolActions.map { Triple(it.kind, it.tool.value, it.targetVersion) })
      .describedAs("the update reaches a uv that the project accepts, so the row names that version")
      .containsExactly(Triple(EvoToolActionDto.Kind.UPGRADE, "uv", "0.13.5"))
  }

  @Test
  fun `a project that asks for an older uv gets no update`() {
    val warning = uvListFailureWarning(error, UnmetUvVersion("<0.10", installed = "0.12.18", updateTarget = null))

    assertThat(warning.toolActions)
      .describedAs("an update moves away from an older uv, so the warning offers none")
      .isEmpty()
  }

  @Test
  fun `another uv failure shows the error and offers nothing`() {
    val warning = uvListFailureWarning(MessageError("error: failed to read the Python list"), unmet = null)

    assertThat(warning.message).contains("failed to read the Python list")
    assertThat(warning.toolActions)
      .describedAs("uv meets the project, so an update is no fix")
      .isEmpty()
  }
}

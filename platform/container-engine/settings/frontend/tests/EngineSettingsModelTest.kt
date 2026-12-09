// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.openapi.options.ConfigurationException
import com.intellij.platform.containerEngine.settings.shared.EngineCallDto
import com.intellij.platform.containerEngine.settings.shared.EngineProblemDto
import com.intellij.platform.containerEngine.settings.shared.EngineSettingsDto
import com.intellij.platform.containerEngine.settings.shared.EngineStatusDto
import com.intellij.platform.containerEngine.settings.shared.normalizeCliPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

@TestApplication
class EngineSettingsModelTest {
  private val docker = EngineSettingsDto("docker", "Docker", "docker", null)
  private val podman = EngineSettingsDto("podman", "Podman", "podman", "/opt/podman")
  private val detectedPath = "/usr/bin/docker"

  private fun model(vararg engines: EngineSettingsDto) = EngineSettingsModel().apply { load(engines.toList()) }

  /** Turns the check box off and types [text], as the user does. */
  private fun EngineSettingsModel.type(providerId: String, text: String) {
    setAutoDetect(providerId, false)
    setText(providerId, text)
  }

  @Test
  fun `the IDE finds no CLI when the field and the detected path have no path`() {
    assertTrue(isCliPathMissing("", null))
    assertTrue(isCliPathMissing("  ", null))
    assertTrue(isCliPathMissing("\"\"", null))
    assertFalse(isCliPathMissing("", detectedPath))
    assertFalse(isCliPathMissing("/opt/docker", null))
  }

  @Test
  fun `only a custom path is saved`() {
    assertEquals("/opt/docker", customExecutableToSave("/opt/docker", detectedPath))
    assertEquals("/opt/docker", customExecutableToSave(" /opt/docker ", null))
    assertNull(customExecutableToSave(detectedPath, detectedPath))
    assertNull(customExecutableToSave("  ", detectedPath))
    assertNull(customExecutableToSave("", null))
  }

  @Test
  fun `the texts of the contexts depend on the engine`() {
    val dockerTexts = contextTexts("docker")
    assertEquals("Contexts", dockerTexts.title)
    assertEquals("Current", dockerTexts.current)
    assertEquals("The IDE uses the current context. To change it, run <code>docker context use &lt;name&gt;</code>.", dockerTexts.hint)
    assertNull(dockerTexts.empty)

    val podmanTexts = contextTexts("podman")
    assertEquals("System connections", podmanTexts.title)
    assertEquals("Default", podmanTexts.current)
    assertEquals(
      "The IDE uses the default system connection. To change it, run <code>podman system connection default &lt;name&gt;</code>.",
      podmanTexts.hint,
    )
    assertEquals("No system connection. The IDE uses the local Podman engine.", podmanTexts.empty)

    val other = contextTexts("containerd")
    assertEquals("Contexts", other.title)
    assertNull(other.hint)
    assertNull(other.empty)
  }

  @Test
  fun `the status line has one text for each status`() {
    assertEquals("Checking…", statusText(null))
    assertEquals("CLI not found", statusText(EngineStatusDto.CliNotFound))
    val cause = "The Podman engine does not run or does not answer."
    assertEquals(cause, statusText(EngineStatusDto.CannotConnect(EngineProblemDto.Reason(cause, outputLines = listOf("line")))))
    assertEquals("No containers", statusText(EngineStatusDto.Connected(0)))
    assertEquals("1 container", statusText(EngineStatusDto.Connected(1)))
    assertEquals("12 containers", statusText(EngineStatusDto.Connected(12)))
  }

  @Test
  fun `a new model shows the detected path while the check box is on, else the saved path`() {
    val model = model(docker, podman)
    assertTrue(model.isAutoDetect("docker"))
    assertFalse(model.isAutoDetect("podman"))
    assertEquals("", model.text("docker"))
    assertEquals("/opt/podman", model.text("podman"))
    model.onInspected("docker", detectedPath)
    model.onInspected("podman", "/usr/bin/podman")
    assertEquals(detectedPath, model.text("docker"))
    assertEquals("/opt/podman", model.text("podman"))
    assertFalse(model.isModified)
  }

  @Test
  fun `the detected path alone does not modify the page and gives no custom path`() {
    val model = model(docker)
    model.onInspected("docker", detectedPath)
    assertFalse(model.isModified)
    assertNull(model.customExecutable("docker"))
    assertEquals(emptyMap<String, String>(), model.customExecutables())
  }

  @Test
  fun `the check box off without a path change is no modification and saves nothing`() {
    val model = model(docker)
    model.onInspected("docker", detectedPath)
    assertTrue(model.setAutoDetect("docker", false))
    assertFalse(model.isAutoDetect("docker"))
    assertEquals(detectedPath, model.text("docker"))
    assertFalse(model.isModified)
    assertNull(model.customExecutable("docker"))
    assertEquals(emptyMap<String, String>(), model.customExecutables())
  }

  @Test
  fun `the check box off with a path equal to the detected path after normalization saves nothing`() {
    val model = model(docker)
    model.onInspected("docker", detectedPath)
    model.type("docker", " \"$detectedPath\" ")
    assertFalse(model.isModified)
    assertNull(model.customExecutable("docker"))
    assertEquals(emptyMap<String, String>(), model.customExecutables())
  }

  @Test
  fun `the check box off with another path modifies the page and saves the path`() {
    val model = model(docker, podman)
    model.onInspected("docker", detectedPath)
    model.type("docker", "/opt/docker")

    assertTrue(model.isModified)
    assertEquals("/opt/docker", model.customExecutable("docker"))
    assertEquals(mapOf("docker" to "/opt/docker", "podman" to "/opt/podman"), model.customExecutables())
  }

  @Test
  fun `a stored path shows the check box off and a toggle on modifies the page and drops the path at the save`() {
    val model = model(docker, podman)
    model.onInspected("podman", "/usr/bin/podman")
    assertFalse(model.isAutoDetect("podman"))
    assertFalse(model.isModified)

    assertTrue(model.setAutoDetect("podman", true))
    assertEquals("/usr/bin/podman", model.text("podman"))
    assertTrue(model.isModified)
    assertNull(model.customExecutable("podman"))
    val toSave = model.customExecutables()
    assertEquals(emptyMap<String, String>(), toSave)

    model.onSaved(toSave)
    assertFalse(model.isModified)
    assertTrue(model.isAutoDetect("podman"))
    assertEquals(listOf(null, null), model.rows.map { it.customExecutable })
  }

  @Test
  fun `a stored path that equals the detected path then a toggle on modifies the page and the save stores nothing`() {
    val model = model(podman)
    model.onInspected("podman", "/opt/podman")
    assertFalse(model.isAutoDetect("podman"))
    assertFalse(model.isModified)

    model.setAutoDetect("podman", true)
    assertTrue(model.isModified)
    val toSave = model.customExecutables()
    assertEquals(emptyMap<String, String>(), toSave)

    model.onSaved(toSave)
    assertFalse(model.isModified)
    assertEquals(listOf(null), model.rows.map { it.customExecutable })
  }

  @Test
  fun `a toggle on and off again shows the stored path again`() {
    val model = model(podman)
    model.onInspected("podman", "/usr/bin/podman")
    model.setAutoDetect("podman", true)
    model.setAutoDetect("podman", false)
    assertEquals("/opt/podman", model.text("podman"))
    assertFalse(model.isModified)
  }

  @Test
  fun `a typed path stays while the check box is on but the page saves none`() {
    val model = model(docker)
    model.onInspected("docker", detectedPath)
    model.type("docker", "/opt/docker")
    model.setAutoDetect("docker", true)
    assertEquals(detectedPath, model.text("docker"))
    assertFalse(model.isModified)
    assertEquals(emptyMap<String, String>(), model.customExecutables())
    model.setAutoDetect("docker", false)
    assertEquals("/opt/docker", model.text("docker"))
    assertTrue(model.isModified)
  }

  @Test
  fun `a path that equals the shown text is not an edit`() {
    val model = model(docker)
    model.onInspected("docker", detectedPath)
    model.setAutoDetect("docker", false)
    assertFalse(model.setText("docker", detectedPath))
    assertTrue(model.setText("docker", "/opt/docker"))
    assertFalse(model.setText("docker", "/opt/docker"))
    assertFalse(model.setAutoDetect("docker", false))
  }

  @Test
  fun `a typed path that equals the detected path, or a blank path, removes the custom path`() {
    val model = model(podman)
    model.onInspected("podman", "/usr/bin/podman")

    model.setText("podman", "/usr/bin/podman")
    assertTrue(model.isModified)
    assertNull(model.customExecutable("podman"))
    assertEquals(emptyMap<String, String>(), model.customExecutables())

    model.setText("podman", "")
    assertTrue(model.isModified)
    assertEquals(emptyMap<String, String>(), model.customExecutables())
  }

  @Test
  fun `an edit back to the saved path is not a modification`() {
    val model = model(podman)
    model.setText("podman", "/other/podman")
    assertTrue(model.isModified)
    model.setText("podman", "/opt/podman")
    assertFalse(model.isModified)
  }

  @Test
  fun `a saved path that equals the detected path is no modification without an edit, and a save drops it`() {
    val model = model(podman)
    assertFalse(model.isModified)
    model.onInspected("podman", "/opt/podman")

    assertFalse(model.isModified)
    assertNull(model.customExecutable("podman"))
    assertEquals(emptyMap<String, String>(), model.customExecutables())

    // An edit to another path is a modification. An edit back to the detected path leaves the saved state, so it is none.
    model.setText("podman", "/other/podman")
    assertTrue(model.isModified)
    model.setText("podman", "/opt/podman")
    assertFalse(model.isModified)

    model.onSaved(model.customExecutables())
    assertFalse(model.isModified)
    assertEquals(listOf(null), model.rows.map { it.customExecutable })
  }

  @Test
  fun `a saved path stays while no inspection ended and when the detected path differs`() {
    val model = model(podman)
    assertFalse(model.isModified)
    assertEquals(mapOf("podman" to "/opt/podman"), model.customExecutables())
    model.onInspected("podman", null)
    assertFalse(model.isModified)
    model.onInspected("podman", "/usr/bin/podman")
    assertFalse(model.isModified)
    assertEquals(mapOf("podman" to "/opt/podman"), model.customExecutables())
  }

  @Test
  fun `a quoted path is the same path without the quotes`() {
    assertEquals("C:/Program Files/Docker/docker.exe", normalizeCliPath(" \"C:/Program Files/Docker/docker.exe\" "))
    assertEquals("C:/Program Files/Docker/docker.exe", customExecutableToSave("\"C:/Program Files/Docker/docker.exe\"", null))
    assertNull(customExecutableToSave("\"$detectedPath\"", detectedPath))
    assertNull(customExecutableToSave("\"\"", null))
  }

  @Test
  fun `a save takes the paths as saved, keeps the check box off, and a reset drops the edits`() {
    val model = model(docker, podman)
    model.type("docker", "/opt/docker")
    model.reset()
    assertFalse(model.isModified)
    assertTrue(model.isAutoDetect("docker"))
    assertEquals("", model.text("docker"))

    model.type("docker", "/opt/docker")
    model.setText("podman", "")
    val toSave = model.customExecutables()
    model.onSaved(toSave)

    assertFalse(model.isModified)
    assertEquals(mapOf("docker" to "/opt/docker"), model.customExecutables())
    assertEquals("/opt/docker", model.text("docker"))
    assertEquals("", model.text("podman"))
    assertEquals(listOf("/opt/docker", null), model.rows.map { it.customExecutable })
    assertFalse(model.isAutoDetect("docker"))
    assertFalse(model.isAutoDetect("podman"))
  }

  @Test
  fun `a failed save gives the text of the page and logs the failure`(): Unit = timeoutRunBlocking {
    var saved: Map<String, String>? = null
    saveChanges(mapOf("docker" to "/opt/docker")) { saved = it }
    assertEquals(mapOf("docker" to "/opt/docker"), saved)

    val failure = assertThrows<ConfigurationException> {
      saveChanges(emptyMap()) { throw IllegalStateException("The store is broken") }
    }
    assertEquals("Cannot save the CLI paths. The IDE log has the details.", failure.messageHtml.toString())
  }

  @Test
  fun `the title of a problem is its cause sentence`() {
    assertEquals("Not found.", problemTitle(EngineProblemDto.Reason("Not found.")))
  }

  @Test
  fun `the details of a problem have the command, the exit code, and the output lines`() {
    assertEquals(emptyList<String>(), problemDetails(EngineProblemDto.Reason("Not found.")))
    assertEquals(listOf("a", "b"), problemDetails(EngineProblemDto.Reason("Not found.", outputLines = listOf("a", "b"))))

    val call = EngineCallDto("podman ps", 125)
    assertEquals(
      listOf("Command: podman ps", "Exit code: 125", "Cannot connect."),
      problemDetails(EngineProblemDto.Reason("x", call, listOf("Cannot connect."))),
    )
    assertEquals(
      listOf("The process did not end in time."),
      problemDetails(EngineProblemDto.Reason("x", EngineCallDto("", null, EngineCallDto.NoExitCode.TIMED_OUT))),
    )
    assertEquals(
      listOf("The process did not start."),
      problemDetails(EngineProblemDto.Reason("x", EngineCallDto(" ", null, EngineCallDto.NoExitCode.NOT_STARTED))),
    )
    assertEquals(
      listOf("The process gave no exit code."),
      problemDetails(EngineProblemDto.Reason("x", EngineCallDto("", null))),
    )
  }
}

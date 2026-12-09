// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.openapi.application.UI
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.platform.containerEngine.settings.shared.ContainerEngineSettingsApi
import com.intellij.platform.containerEngine.settings.shared.EngineCallDto
import com.intellij.platform.containerEngine.settings.shared.EngineContextDto
import com.intellij.platform.containerEngine.settings.shared.EngineInspectionDto
import com.intellij.platform.containerEngine.settings.shared.EngineProblemDto
import com.intellij.platform.containerEngine.settings.shared.EngineSettingsDto
import com.intellij.platform.containerEngine.settings.shared.EngineStatusDto
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBTextField
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Collections
import javax.swing.JEditorPane
import javax.swing.JLabel
import javax.swing.JScrollPane
import kotlin.coroutines.coroutineContext

@TestApplication
class ContainerEnginesPageTest {
  private val docker = EngineSettingsDto("docker", "Docker", "docker", null)
  private val podman = EngineSettingsDto("podman", "Podman", "podman", "/opt/podman")
  private val detectedPath = "/usr/bin/docker"
  private val connected = EngineStatusDto.Connected(12)

  /** The answers of [ContainerEngineSettingsApi] come from [inspect]. [inspected] holds each call of `inspect`. */
  private class FakeApi(
    private val engines: List<EngineSettingsDto>,
    private val inspect: suspend (String, String?) -> EngineInspectionDto,
  ) : ContainerEngineSettingsApi {
    val inspected: MutableList<Pair<String, String?>> = Collections.synchronizedList(ArrayList())

    override suspend fun engines(): List<EngineSettingsDto> = engines

    override suspend fun inspect(providerId: String, customExecutable: String?): EngineInspectionDto {
      inspected += providerId to customExecutable
      return inspect.invoke(providerId, customExecutable)
    }

    override suspend fun saveCustomExecutables(customExecutables: Map<String, String>) = Unit
  }

  private class Shown(val page: ContainerEnginesPage) {
    val splitter = page.component as Splitter
    val list: JBList<*> = UIUtil.findComponentOfType(splitter.firstComponent, JBList::class.java)!!
    val holder: DetailHolder = UIUtil.findComponentOfType(splitter.secondComponent, DetailHolder::class.java)!!

    /** The path field of the detail, or null while no detail shows. */
    val pathField: JBTextField? get() = UIUtil.findComponentOfType(holder, JBTextField::class.java)

    val autoDetect: JBCheckBox get() = UIUtil.findComponentOfType(holder, JBCheckBox::class.java)!!

    val browseButtonVisible: Boolean get() = UIUtil.findComponentOfType(holder, TextFieldWithBrowseButton::class.java)!!.button.isVisible

    /** The hint under the path field as the page renders it. It is empty when the field has no hint. */
    val pathHint: String get() = UIUtil.findComponentsOfType(holder, JEditorPane::class.java).first().renderedText()

    /** The hint under the contexts as the page renders it. */
    val contextHint: String get() = UIUtil.findComponentsOfType(holder, JEditorPane::class.java)[1].renderedText()

    private val statusIcon: JBLabel get() = UIUtil.findComponentsOfType(holder, JBLabel::class.java).last()

    private val statusPane: JEditorPane get() = UIUtil.findComponentsOfType(holder, JEditorPane::class.java).last()

    /** True when the status line has the Details link. */
    val detailsLink: ActionLink get() = UIUtil.findComponentOfType(holder, ActionLink::class.java)!!

    val hasDetailsLink: Boolean get() = detailsLink.isVisible

    /** The text of the status line without the Details link. */
    val statusText: String get() = statusPane.renderedText()

    /** True when the status line shows the warning icon. */
    val hasWarningIcon: Boolean get() = statusIcon.isVisible && statusIcon.icon != null

    val contextTable: JBTable get() = UIUtil.findComponentOfType(holder, JBTable::class.java)!!

    val hasDetail: Boolean get() = pathField != null
  }

  private fun inspection(detected: String?, status: EngineStatusDto, vararg contexts: EngineContextDto) =
    EngineInspectionDto(detected, contexts.toList(), status)

  /**
   * Runs [block] with a scope for the page.
   * The page starts a coroutine for each inspection, and `timeoutRunBlocking` waits for it. So the scope ends after [block].
   */
  private suspend fun inPageScope(block: suspend (CoroutineScope) -> Unit) {
    val scope = CoroutineScope(coroutineContext + Job(coroutineContext.job))
    try {
      block(scope)
    }
    finally {
      scope.cancel()
    }
  }

  private suspend fun ui(block: () -> Unit) = withContext(Dispatchers.UI) { block() }

  /** Waits until [condition] holds on the UI thread. The test timeout ends a wait that does not end. */
  private suspend fun awaitUi(condition: () -> Boolean) {
    while (!withContext(Dispatchers.UI) { condition() }) delay(20)
  }

  private suspend fun openPage(scope: CoroutineScope, api: FakeApi): Shown {
    val shown = withContext(Dispatchers.UI) { Shown(ContainerEnginesPage(scope, { api })) }
    withContext(Dispatchers.UI) { shown.page.start() }
    awaitUi { shown.hasDetail && shown.statusText != "Checking…" }
    return shown
  }

  @Test
  fun `the page selects the first engine after it shows the engines`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val api = FakeApi(listOf(docker, podman)) { _, _ -> inspection(detectedPath, connected) }
      val shown = openPage(scope, api)
      val result = withContext(Dispatchers.UI) { shown.list.selectedIndex to shown.list.model.size }
      assertEquals(0 to 2, result)
    }
  }

  @Test
  fun `the page shows nothing selected for no engine`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val result = withContext(Dispatchers.UI) {
        val shown = Shown(ContainerEnginesPage(scope, { FakeApi(emptyList()) { _, _ -> error("no call") } }))
        shown.page.showEngines(emptyList())
        listOf(shown.list.selectedIndex, if (shown.hasDetail) 1 else 0)
      }
      assertEquals(listOf(-1, 0), result)
    }
  }


  @Test
  fun `an engine with the CLI in the PATH shows the check box on, the disabled field with the detected path and no hint`(): Unit =
    timeoutRunBlocking {
      inPageScope { scope ->
        val api = FakeApi(listOf(docker)) { _, _ ->
          inspection(detectedPath, connected, EngineContextDto("default", "unix:///var/run/docker.sock", true))
        }
        val shown = openPage(scope, api)
        val result = withContext(Dispatchers.UI) {
          listOf(
            shown.pathField!!.text, shown.pathHint, shown.statusText, shown.page.isModified,
            shown.autoDetect.isSelected, shown.pathField!!.isEnabled, shown.browseButtonVisible,
          )
        }
        assertEquals(listOf(detectedPath, "", "12 containers", false, true, false, false), result)
        assertEquals(listOf("docker" to null), api.inspected.toList())
      }
    }

  @Test
  fun `the check box has its label and the field has its label`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val shown = openPage(scope, FakeApi(listOf(docker)) { _, _ -> inspection(detectedPath, connected) })
      val result = withContext(Dispatchers.UI) {
        listOf(shown.autoDetect.text, UIUtil.findComponentsOfType(shown.holder, JLabel::class.java).map { it.text }.contains("CLI path:"))
      }
      assertEquals(listOf("Detect the CLI automatically", true), result)
    }
  }

  @Test
  fun `an engine without a CLI shows the placeholder, the hint to clear the check box and the status`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val api = FakeApi(listOf(docker)) { _, _ -> inspection(null, EngineStatusDto.CliNotFound) }
      val shown = openPage(scope, api)
      val result = withContext(Dispatchers.UI) {
        listOf(shown.pathField!!.text, shown.pathField!!.emptyText.text, shown.pathHint, shown.statusText, shown.hasDetailsLink)
      }
      val hint = "The IDE did not find the CLI. To enter its path, clear the check box."
      assertEquals(listOf("", "Path of the Docker CLI", hint, "CLI not found", false), result)

      ui { shown.autoDetect.doClick() }
      assertEquals("The IDE did not find the CLI. Enter its path.", withContext(Dispatchers.UI) { shown.pathHint })
    }
  }

  @Test
  fun `a saved custom path shows the check box off, the editable field with the path and the Browse button`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val api = FakeApi(listOf(podman)) { _, custom ->
        inspection("/usr/bin/podman", connected).also { assertEquals("/opt/podman", custom) }
      }
      val shown = openPage(scope, api)
      val result = withContext(Dispatchers.UI) {
        listOf(
          shown.pathField!!.text, shown.pathHint, shown.page.isModified,
          shown.autoDetect.isSelected, shown.pathField!!.isEnabled, shown.browseButtonVisible,
        )
      }
      assertEquals(listOf("/opt/podman", "", false, false, true, true), result)
    }
  }

  @Test
  fun `a toggle of the check box off keeps the detected path and does not modify the page`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val api = FakeApi(listOf(docker)) { _, _ -> inspection(detectedPath, connected) }
      val shown = openPage(scope, api)
      ui { shown.autoDetect.doClick() }
      val result = withContext(Dispatchers.UI) {
        listOf(shown.pathField!!.text, shown.page.isModified, shown.pathField!!.isEnabled, shown.browseButtonVisible)
      }
      assertEquals(listOf(detectedPath, false, true, true), result)
    }
  }

  @Test
  fun `a typed path modifies the page and inspects the engine with that path`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val api = FakeApi(listOf(docker)) { _, custom ->
        if (custom == null) inspection(detectedPath, connected)
        else inspection(detectedPath, EngineStatusDto.CannotConnect(
          EngineProblemDto.Reason("The Docker CLI failed with the exit code 1.", outputLines = listOf("no daemon")),
        ))
      }
      val shown = openPage(scope, api)

      ui { shown.autoDetect.doClick() }
      ui { shown.pathField!!.text = "/opt/docker" }
      val typed = withContext(Dispatchers.UI) { listOf(shown.page.isModified, shown.statusText) }
      assertEquals(listOf(true, "Checking…"), typed)

      awaitUi { shown.statusText == "The Docker CLI failed with the exit code 1." }
      assertEquals(listOf("docker" to null, "docker" to null, "docker" to "/opt/docker"), api.inspected.toList())
      assertTrue(withContext(Dispatchers.UI) { shown.hasDetailsLink })
    }
  }

  @Test
  fun `a toggle of the check box on shows the detected path and the page inspects the engine without the typed path`(): Unit =
    timeoutRunBlocking {
      inPageScope { scope ->
        val api = FakeApi(listOf(docker)) { _, _ -> inspection(detectedPath, connected) }
        val shown = openPage(scope, api)
        ui { shown.autoDetect.doClick() }
        ui { shown.pathField!!.text = "/opt/docker" }
        assertTrue(withContext(Dispatchers.UI) { shown.page.isModified })

        ui { shown.autoDetect.doClick() }

        val result = withContext(Dispatchers.UI) { listOf(shown.pathField!!.text, shown.page.isModified, shown.pathField!!.isEnabled) }
        assertEquals(listOf(detectedPath, false, false), result)
        awaitUi { api.inspected.size >= 3 && shown.statusText == "12 containers" }
        assertEquals(null, api.inspected.last().second)
      }
    }

  @Test
  fun `a stored path then a toggle on modifies the page and the apply drops the path`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val api = FakeApi(listOf(podman)) { _, _ -> inspection("/usr/bin/podman", connected) }
      val shown = openPage(scope, api)
      ui { shown.autoDetect.doClick() }
      val result = withContext(Dispatchers.UI) { listOf(shown.pathField!!.text, shown.page.isModified, shown.browseButtonVisible) }
      assertEquals(listOf("/usr/bin/podman", true, false), result)
    }
  }

  @Test
  fun `a new selection shows the detail of that engine and a reset drops the edit`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val api = FakeApi(listOf(docker, podman)) { id, _ -> inspection("/usr/bin/$id", connected) }
      val shown = openPage(scope, api)
      awaitUi { api.inspected.map { it.first }.toSet().size == 2 }

      ui { shown.autoDetect.doClick() }
      ui { shown.pathField!!.text = "/opt/docker" }
      ui { shown.list.selectedIndex = 1 }
      awaitUi { shown.pathField!!.text == "/opt/podman" }
      ui { shown.list.selectedIndex = 0 }
      assertEquals("/opt/docker", withContext(Dispatchers.UI) { shown.pathField!!.text })
      assertFalse(withContext(Dispatchers.UI) { shown.autoDetect.isSelected })

      val afterReset = withContext(Dispatchers.UI) {
        shown.page.reset()
        listOf(shown.pathField!!.text, shown.page.isModified, shown.autoDetect.isSelected)
      }
      assertEquals(listOf("/usr/bin/docker", false, true), afterReset)
    }
  }

  @Test
  fun `a failed read shows the error in the list`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val lines = withContext(Dispatchers.UI) {
        val shown = Shown(ContainerEnginesPage(scope, { error("no backend") }))
        shown.page.showLoadFailure()
        shown.list.emptyText.wrappedFragmentsIterable.map { it.toString() }
      }
      assertEquals(listOf("Cannot load the container engines. The IDE log has the details."), lines)
    }
  }

  @Test
  fun `a context table of Podman without a system connection shows its empty text`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val api = FakeApi(listOf(podman)) { _, _ -> inspection("/usr/bin/podman", connected) }
      val shown = withContext(Dispatchers.UI) { Shown(ContainerEnginesPage(scope, { api })) }
      withContext(Dispatchers.UI) {
        shown.page.showEngines(listOf(podman.copy(customExecutable = null)))
        shown.page.showInspection("podman", inspection("/usr/bin/podman", connected))
      }
      val table = withContext(Dispatchers.UI) { shown.contextTable }
      val lines = withContext(Dispatchers.UI) { table.emptyText.wrappedFragmentsIterable.map { it.toString() } }
      assertEquals(listOf("No system connection. The IDE uses the local Podman engine."), lines)
      assertFalse(withContext(Dispatchers.UI) { shown.hasDetailsLink })
    }
  }

  @Test
  fun `the contexts show in a table with the current context marked`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val api = FakeApi(listOf(docker)) { _, _ ->
        inspection(
          detectedPath, connected,
          EngineContextDto("default", "unix:///var/run/docker.sock", false),
          EngineContextDto("desktop-linux", "npipe:////./pipe/dockerDesktopLinuxEngine", true),
        )
      }
      val shown = openPage(scope, api)
      val result = withContext(Dispatchers.UI) {
        val table = shown.contextTable
        listOf(
          table.rowCount, table.getValueAt(1, 0), table.getValueAt(1, 1), table.getValueAt(1, 2), table.getValueAt(0, 2),
          UIUtil.getParentOfType(JScrollPane::class.java, table)!!.isVisible,
        )
      }
      assertEquals(
        listOf(2, "desktop-linux", "npipe:////./pipe/dockerDesktopLinuxEngine", "Current", "", true),
        result,
      )
    }
  }

  @Test
  fun `the hint under the contexts reads the name placeholder in the text`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val api = FakeApi(listOf(docker, podman)) { id, _ -> inspection("/usr/bin/$id", connected) }
      val shown = openPage(scope, api)
      val docker = withContext(Dispatchers.UI) { shown.contextHint }
      assertEquals("The IDE uses the current context. To change it, run docker context use <name>.", docker)

      ui { shown.list.selectedIndex = 1 }
      awaitUi { shown.pathField!!.text == "/opt/podman" }
      val podman = withContext(Dispatchers.UI) { shown.contextHint }
      assertEquals("The IDE uses the default system connection. To change it, run podman system connection default <name>.", podman)
    }
  }

  @Test
  fun `the marker of the current row is Current for Docker and Default for Podman`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val api = FakeApi(listOf(docker, podman)) { id, _ -> inspection("/usr/bin/$id", connected, EngineContextDto("x", "e", true)) }
      val shown = openPage(scope, api)
      val dockerMarker = withContext(Dispatchers.UI) { shown.contextTable.getValueAt(0, 2) }
      ui { shown.list.selectedIndex = 1 }
      awaitUi { shown.pathField!!.text == "/opt/podman" }
      awaitUi { shown.contextTable.rowCount == 1 }
      val podmanMarker = withContext(Dispatchers.UI) { shown.contextTable.getValueAt(0, 2) }
      assertEquals(listOf("Current", "Default"), listOf(dockerMarker, podmanMarker))
    }
  }

  @Test
  fun `a reset inspects the engine again with the saved path and shows its status`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val api = FakeApi(listOf(docker)) { _, custom ->
        if (custom == "/bad") inspection(detectedPath, EngineStatusDto.CliNotFound) else inspection(detectedPath, connected)
      }
      val shown = openPage(scope, api)

      ui { shown.autoDetect.doClick() }
      ui { shown.pathField!!.text = "/bad" }
      awaitUi { shown.statusText == "CLI not found" }

      ui { shown.page.reset() }
      awaitUi { shown.statusText == "12 containers" }
      val result = withContext(Dispatchers.UI) { listOf(shown.pathField!!.text, shown.page.isModified, shown.autoDetect.isSelected) }
      assertEquals(listOf(detectedPath, false, true), result)
      assertEquals(listOf("docker" to null, "docker" to null, "docker" to "/bad", "docker" to null), api.inspected.toList())
    }
  }

  @Test
  fun `the result of a dropped path does not land after a reset`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val api = FakeApi(listOf(docker)) { _, custom ->
        if (custom == "/slow") {
          delay(800)
          inspection(detectedPath, EngineStatusDto.CliNotFound)
        }
        else inspection(detectedPath, connected)
      }
      val shown = openPage(scope, api)

      ui { shown.autoDetect.doClick() }
      ui { shown.pathField!!.text = "/slow" }
      awaitUi { api.inspected.any { it.second == "/slow" } }
      ui { shown.page.reset() }
      awaitUi { shown.statusText == "12 containers" }
      delay(1200)

      assertEquals("12 containers", withContext(Dispatchers.UI) { shown.statusText })
    }
  }

  @Test
  fun `a failed call shows the neutral cause sentence and the message as a detail line, and keeps the detected path`(): Unit =
    timeoutRunBlocking {
      inPageScope { scope ->
        val api = FakeApi(listOf(docker)) { _, custom ->
          if (custom == null) inspection(detectedPath, connected) else throw IllegalStateException("no backend")
        }
        val shown = openPage(scope, api)

        ui { shown.autoDetect.doClick() }
        ui { shown.pathField!!.text = "/opt/docker" }
        awaitUi { shown.statusText == "The IDE cannot check the engine." }

        val result = withContext(Dispatchers.UI) { listOf(shown.pathField!!.text, shown.page.isModified, shown.hasDetailsLink) }
        assertEquals(listOf("/opt/docker", true, true), result)
        assertTrue(withContext(Dispatchers.UI) { shown.detailsLink.isFocusable })
      }
    }

  @Test
  fun `a failed engine shows the warning icon and the cause sentence, and the Details link only when the failure has details`(): Unit =
    timeoutRunBlocking {
      inPageScope { scope ->
        val cause = "The Podman engine does not run or does not answer."
        val problem = EngineProblemDto.Reason(cause, EngineCallDto("podman ps", 125), listOf("Cannot connect to Podman."))
        val api = FakeApi(listOf(podman)) { _, _ -> inspection("/usr/bin/podman", EngineStatusDto.CannotConnect(problem)) }
        val shown = openPage(scope, api)
        val failed = withContext(Dispatchers.UI) {
          listOf(shown.statusText, shown.hasWarningIcon, shown.hasDetailsLink)
        }
        assertEquals(listOf(cause, true, true), failed)
        assertTrue(withContext(Dispatchers.UI) { shown.detailsLink.isFocusable })

        withContext(Dispatchers.UI) {
          shown.page.showInspection("podman", inspection("/usr/bin/podman", EngineStatusDto.CannotConnect(EngineProblemDto.Reason(cause))))
        }
        val withoutDetails = withContext(Dispatchers.UI) { listOf(shown.statusText, shown.hasDetailsLink) }
        assertEquals(listOf(cause, false), withoutDetails)

        withContext(Dispatchers.UI) { shown.page.showInspection("podman", inspection("/usr/bin/podman", connected)) }
        val connectedState = withContext(Dispatchers.UI) {
          listOf(shown.statusText, shown.hasWarningIcon, shown.hasDetailsLink)
        }
        assertEquals(listOf("12 containers", false, false), connectedState)
      }
    }

  @Test
  fun `a long cause sentence does not widen the minimum width of the detail`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val api = FakeApi(listOf(podman)) { _, _ -> inspection("/usr/bin/podman", connected) }
      val shown = openPage(scope, api)
      val widths = withContext(Dispatchers.UI) {
        val before = shown.holder.minimumSize.width
        val long = "The engine did not answer in time because the connection is slow. ".repeat(6)
        shown.page.showInspection("podman", inspection("/usr/bin/podman", EngineStatusDto.CannotConnect(EngineProblemDto.Reason(long))))
        before to shown.holder.minimumSize.width
      }
      assertTrue(widths.second <= widths.first, "minimum width before ${widths.first}, after ${widths.second}")
    }
  }
}

/** Returns the text that the pane shows, without the markup. The text of an entity is the character, so `&lt;` reads `<`. */
private fun JEditorPane.renderedText(): String = document.getText(0, document.length).replace(Regex("""\s+"""), " ").trim()

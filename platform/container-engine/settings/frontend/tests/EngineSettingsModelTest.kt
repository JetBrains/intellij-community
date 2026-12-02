// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.platform.containerEngine.settings.shared.AccessEnvironmentDto
import com.intellij.platform.containerEngine.settings.shared.EngineCandidateDto
import com.intellij.openapi.options.ConfigurationException
import com.intellij.platform.containerEngine.settings.shared.EngineConnectionChangesDto
import com.intellij.platform.containerEngine.settings.shared.EngineConnectionDto
import com.intellij.platform.containerEngine.settings.shared.EngineDiscoveryDto
import com.intellij.platform.containerEngine.settings.shared.EngineProblemDto
import com.intellij.platform.containerEngine.settings.shared.EngineSaveProblemDto
import com.intellij.platform.containerEngine.settings.shared.EngineSaveResultDto
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class EngineSettingsModelTest {
  private val docker = "docker"
  private val podman = "podman"
  private val local = AccessEnvironmentDto(null, "Local")
  private val other = AccessEnvironmentDto("/wsl/Ubuntu", "Ubuntu")

  private val desktop = EngineCandidateDto("Docker (desktop-linux)", docker, local, mapOf("context" to "desktop-linux"))
  private val colima = EngineCandidateDto("Docker (colima)", docker, local, mapOf("context" to "colima"))
  private val machine = EngineCandidateDto("Podman (machine)", podman, local, mapOf("connection" to "machine"))
  private val desktopDefault = desktop.copy(isToolDefault = true)

  @Test
  fun `the result of discovery becomes candidates and does not modify the page`(): Unit = timeoutRunBlocking {
    val model = model()
    val results = mapOf(docker to found(desktop, colima), podman to found(machine))
    coroutineScope {
      EngineDiscovery(this) { _, providerId -> results.getValue(providerId) }.startInto(model, listOf(docker, podman))
    }

    assertEquals(setOf(desktop, colima, machine), model.rows.map { (it as EngineRow.Detected).candidate }.toSet())
    assertFalse(model.isModified)
  }

  @Test
  fun `the discovery runs once for each environment, and a failed call gives no candidates and a problem`(): Unit = timeoutRunBlocking {
    val model = model()
    var calls = 0
    coroutineScope {
      val discovery = EngineDiscovery(this) { _, providerId ->
        calls++
        if (providerId == podman) throw IllegalStateException("no engine") else found(desktop)
      }
      discovery.startInto(model, listOf(docker, podman))
      discovery.start(local, listOf(docker), { _, _ -> error("The second start must not start a provider") }) { _, _, _ ->
        error("The second start must not run the discovery")
      }
    }

    assertEquals(2, calls)
    assertEquals(listOf(EngineRow.Detected(desktop)), model.rows)
    assertFalse(model.isDiscovering)
    assertEquals(listOf(DiscoveryProblem(local, podman, failed(null, "no engine"))), model.discoveryProblems)
  }

  @Test
  fun `a running discovery is busy until its result comes`() {
    val model = model()
    model.onDiscoveryStarted(local, docker)
    model.onDiscoveryStarted(local, podman)
    assertTrue(model.isDiscovering)

    model.onDiscovered(local, docker, found(desktop))
    assertTrue(model.isDiscovering)
    model.onDiscovered(local, podman, found())
    assertFalse(model.isDiscovering)
  }

  @Test
  fun `an absent executable gives its reason`() {
    val model = model()
    model.onDiscoveryStarted(local, docker)
    model.onDiscovered(local, docker, problem(EngineProblemDto.Reason("docker is not found in Local.")))

    assertEquals(listOf(DiscoveryProblem(local, docker, "docker is not found in Local.")), model.discoveryProblems)
    assertEquals(emptyList<EngineRow>(), model.rows)
    assertFalse(model.isDiscovering)
  }

  @Test
  fun `a failure gives the exit code and the first line of stderr`() {
    val model = model()
    model.onDiscovered(local, docker, problem(EngineProblemDto.CliFailed(1, "Error: the host is down")))
    assertEquals("The CLI failed (exit code 1): Error: the host is down", model.discoveryProblems.single().reason)

    model.onDiscovered(local, docker, problem(EngineProblemDto.CliFailed(125, null)))
    assertEquals(ContainerEngineSettingsBundle.message("problem.cli.failed.exit.code", "125"), model.discoveryProblems.single().reason)
    model.onDiscovered(local, docker, problem(EngineProblemDto.CliFailed(null, "Error")))
    assertEquals(ContainerEngineSettingsBundle.message("problem.cli.failed.output", "Error"), model.discoveryProblems.single().reason)
    model.onDiscovered(local, docker, problem(EngineProblemDto.CliFailed(null, null)))
    assertEquals(ContainerEngineSettingsBundle.message("problem.cli.failed"), model.discoveryProblems.single().reason)
  }

  @Test
  fun `a success without candidates is not a problem`() {
    val model = model()
    model.onDiscoveryStarted(local, docker)
    model.onDiscovered(local, docker, found())
    assertEquals(emptyList<DiscoveryProblem>(), model.discoveryProblems)
    assertEquals(emptyList<EngineRow>(), model.rows)
    assertFalse(model.isDiscovering)
  }

  @Test
  fun `a success after a failure clears the problem and shows the candidates`() {
    val model = model()
    model.onDiscovered(local, docker, problem(EngineProblemDto.CliFailed(1, "Error")))
    assertEquals(1, model.discoveryProblems.size)

    model.onDiscovered(local, docker, found(desktop))
    assertEquals(emptyList<DiscoveryProblem>(), model.discoveryProblems)
    assertEquals(listOf(EngineRow.Detected(desktop)), model.rows)
  }

  @Test
  fun `a failure after a success drops the candidates`() {
    val model = model()
    model.onDiscovered(local, docker, found(desktop))
    model.onDiscovered(local, docker, problem(EngineProblemDto.Reason("gone")))
    assertEquals(emptyList<EngineRow>(), model.rows)
    assertEquals(listOf("gone"), model.discoveryProblems.map { it.reason })
  }

  @Test
  fun `two providers with different outcomes`(): Unit = timeoutRunBlocking {
    val model = model()
    val results = mapOf(docker to problem(EngineProblemDto.CliFailed(1, "Cannot reach the host")), podman to found(machine))
    coroutineScope {
      EngineDiscovery(this) { _, providerId -> results.getValue(providerId) }.startInto(model, listOf(docker, podman))
    }

    assertEquals(listOf(DiscoveryProblem(local, docker, failed(1, "Cannot reach the host"))), model.discoveryProblems)
    assertEquals(listOf(EngineRow.Detected(machine)), model.rows)
    assertFalse(model.isDiscovering)
  }

  @Test
  fun `the problems of two access environments stay apart`() {
    val model = model()
    model.onDiscovered(local, docker, problem(EngineProblemDto.Reason("local")))
    model.onDiscovered(other, docker, problem(EngineProblemDto.Reason("other")))
    model.onDiscovered(local, docker, found())
    assertEquals(listOf(DiscoveryProblem(other, docker, "other")), model.discoveryProblems)
  }

  @Test
  fun `a candidate that equals a saved connection is hidden`() {
    val model = model()
    model.load(listOf(saved("1", "My Docker", docker, desktop.parameters)))
    model.onDiscovered(local, docker, found(desktop, colima))

    assertEquals(listOf("My Docker", colima.name), model.rows.map { it.name })
    assertFalse(model.isModified)
  }

  @Test
  fun `the default of the tool comes first among the candidates of its provider`() {
    val model = model()
    val root = EngineCandidateDto("Podman (root)", podman, local, mapOf("connection" to "root"), isToolDefault = true)
    model.onDiscovered(local, docker, found(colima, desktopDefault))
    model.onDiscovered(local, podman, found(machine, root))

    assertEquals(listOf(desktopDefault, colima, root, machine), model.rows.map { (it as EngineRow.Detected).candidate })
  }

  @Test
  fun `a detected candidate tells when it is the default of the tool`() {
    val model = model()
    model.onDiscovered(local, docker, found(desktopDefault, colima))

    assertEquals("Detected · Default of docker", model.tag(EngineRow.Detected(desktopDefault), "docker"))
    assertEquals("Detected", model.tag(EngineRow.Detected(colima), "docker"))
    assertEquals("Detected", model.tag(EngineRow.Detected(desktopDefault), null))
  }

  @Test
  fun `a saved connection that equals the default of the tool tells it`() {
    val model = model()
    model.load(listOf(saved("1", "My Docker", docker, desktopDefault.parameters), saved("2", "Colima", docker, colima.parameters)))
    assertNull(model.tag(model.rows[0], "docker"))

    model.onDiscovered(local, docker, found(desktopDefault, colima))
    assertEquals(listOf("Default of docker", null), model.rows.map { model.tag(it, "docker") })
  }

  @Test
  fun `an added default of the tool tells it in the draft tag`() {
    val model = model()
    model.onDiscovered(local, docker, found(desktopDefault))
    val draftKey = model.adopt(EngineRowKey.Detected(desktopDefault))!!

    assertEquals("Not saved · Default of docker", model.tag(model.row(draftKey)!!, "docker"))
    model.setParameters(draftKey, colima.parameters)
    assertEquals("Not saved", model.tag(model.row(draftKey)!!, "docker"))
  }

  @Test
  fun `an added candidate becomes a draft in its place and apply gives a new connection`() {
    val model = model()
    model.onDiscovered(local, docker, found(desktop, colima))

    val draftKey = model.adopt(EngineRowKey.Detected(desktop))!!
    assertTrue(model.isModified)
    val draft = model.rows.first() as EngineRow.Draft
    assertEquals(draftKey, draft.key)
    assertEquals(desktop, draft.candidate)
    assertEquals(EngineRow.Detected(colima), model.rows[1])

    val changes = model.saveAll()
    val added = EngineConnectionDto("id-0", desktop.name, desktop.providerId, desktop.accessEnvironment, desktop.parameters)
    assertEquals(EngineConnectionChanges(emptyList(), emptyList(), listOf(added), mapOf(draftKey to EngineRowKey.Saved("id-0"))), changes)
    assertEquals(listOf(EngineRow.Saved(added), EngineRow.Detected(colima)), model.rows)
    assertFalse(model.isModified)
  }

  @Test
  fun `reset returns an added candidate to the detected state and drops a manual draft`() {
    val model = model()
    model.onDiscovered(local, docker, found(desktop))
    val adopted = model.adopt(EngineRowKey.Detected(desktop))!!
    model.setName(adopted, "Renamed")
    model.addDraft("Podman", podman, local)
    assertEquals(2, model.rows.size)

    model.reset()
    assertEquals(listOf(EngineRow.Detected(desktop)), model.rows)
    assertFalse(model.isModified)
  }

  @Test
  fun `a rename of a saved connection keeps the id`() {
    val original = saved("1", "Docker", docker, desktop.parameters)
    val model = model()
    model.load(listOf(original))
    val key = EngineRowKey.Saved(original.id)

    model.setName(key, "Docker Desktop")
    assertTrue(model.isModified)
    model.setName(key, "Docker")
    assertFalse(model.isModified)
    model.setName(key, "Docker Desktop")
    val changes = model.saveAll()

    val renamed = original.copy(name = "Docker Desktop")
    assertEquals(EngineConnectionChanges(emptyList(), listOf(renamed), emptyList(), emptyMap()), changes)
    assertEquals(listOf(EngineRow.Saved(renamed)), model.rows)
    assertFalse(model.isModified)
  }

  @Test
  fun `a removal is given on apply only`() {
    val connection = saved("1", "Docker", docker, desktop.parameters)
    val model = model()
    model.load(listOf(connection))
    model.onDiscovered(local, docker, found(desktop))
    assertEquals(listOf(EngineRow.Saved(connection)), model.rows)

    assertTrue(model.remove(EngineRowKey.Saved(connection.id)))
    assertTrue(model.isModified)
    assertEquals(listOf(EngineRow.Detected(desktop)), model.rows)
    assertFalse(model.remove(EngineRowKey.Detected(desktop)))

    model.reset()
    assertEquals(listOf(EngineRow.Saved(connection)), model.rows)

    model.setName(EngineRowKey.Saved(connection.id), "Renamed")
    model.remove(EngineRowKey.Saved(connection.id))
    assertEquals(EngineConnectionChanges(listOf("1"), emptyList(), emptyList(), emptyMap()), model.saveAll())
    assertEquals(listOf(EngineRow.Detected(desktop)), model.rows)
    assertFalse(model.isModified)
  }

  @Test
  fun `a load keeps the edits of the connections that stay`() {
    val first = saved("1", "Docker", docker, emptyMap())
    val second = saved("2", "Podman", podman, emptyMap())
    val model = model()
    model.load(listOf(first, second))
    model.setName(EngineRowKey.Saved("1"), "Renamed")
    model.remove(EngineRowKey.Saved("2"))
    model.addDraft("Draft", docker, local)

    model.load(listOf(first))
    assertEquals(listOf("Renamed", "Draft"), model.rows.map { it.name })
    val changes = model.saveAll()
    assertEquals(emptyList<String>(), changes.removed)
    assertEquals(listOf(first.copy(name = "Renamed")), changes.updated)
  }

  @Test
  fun `the changes do not change the model`() {
    val connection = saved("1", "Docker", docker, emptyMap())
    val model = model()
    model.load(listOf(connection))
    model.setName(EngineRowKey.Saved("1"), "Renamed")
    model.addDraft("Podman", podman, local)
    val rows = model.rows

    model.changes()
    assertEquals(rows, model.rows)
    assertTrue(model.isModified)
  }

  @Test
  fun `a successful save shows the stored connections and the page is not modified`(): Unit = timeoutRunBlocking {
    val connection = saved("1", "Docker", docker, emptyMap())
    val model = model()
    model.load(listOf(connection))
    model.setName(EngineRowKey.Saved("1"), "Renamed")
    val draft = model.addDraft("Podman", podman, local)
    val changes = model.changes()
    var sent: EngineConnectionChangesDto? = null
    val stored = listOf(connection.copy(name = "Renamed"), changes.added.single())

    model.onSaved(saveChanges(changes) { sent = it; EngineSaveResultDto.Saved(stored) })

    assertEquals(EngineConnectionChangesDto(emptyList(), listOf(connection.copy(name = "Renamed")), changes.added), sent)
    assertEquals(stored.map { EngineRow.Saved(it) }, model.rows)
    assertEquals(EngineRowKey.Saved("id-0"), changes.savedKeys[draft])
    assertFalse(model.isModified)
  }

  @Test
  fun `a refused save throws its text and the page keeps the edits`(): Unit = timeoutRunBlocking {
    val connection = saved("1", "Docker", docker, emptyMap())
    val model = model()
    model.load(listOf(connection))
    model.remove(EngineRowKey.Saved("1"))
    model.addDraft("Podman", podman, local)
    val rows = model.rows
    val problem = EngineSaveProblemDto.EnvironmentUnavailable("Podman", "Ubuntu")

    val failure = runCatching { model.onSaved(saveChanges(model.changes()) { EngineSaveResultDto.Failed(problem) }) }.exceptionOrNull()

    assertInstanceOf(ConfigurationException::class.java, failure)
    assertEquals(ContainerEngineSettingsBundle.message("error.save.environment", "Podman", "Ubuntu"), failure!!.message)
    assertEquals(rows, model.rows)
    assertTrue(model.isModified)
  }

  @Test
  fun `a failed call throws a general text and the page keeps the edits`(): Unit = timeoutRunBlocking {
    val model = model()
    model.addDraft("Docker", docker, local)

    val failure = runCatching { model.onSaved(saveChanges(model.changes()) { throw IllegalStateException("The backend is gone") }) }
      .exceptionOrNull()

    assertInstanceOf(ConfigurationException::class.java, failure)
    assertEquals(ContainerEngineSettingsBundle.message("error.save.failed"), failure!!.message)
    assertEquals(listOf("Docker"), model.rows.map { it.name })
    assertTrue(model.isModified)
  }

  @Test
  fun `each refusal of the store has its text`() {
    assertEquals(ContainerEngineSettingsBundle.message("error.save.missing", "Docker"),
                 saveProblemText(EngineSaveProblemDto.ConnectionMissing("Docker")))
    assertEquals(ContainerEngineSettingsBundle.message("error.save.duplicate", "Docker"), saveProblemText(EngineSaveProblemDto.DuplicateId("Docker")))
    assertEquals("Cannot save the engine connection 'Docker': the environment 'Ubuntu' is not available.",
                 saveProblemText(EngineSaveProblemDto.EnvironmentUnavailable("Docker", "Ubuntu")))
  }

  @Test
  fun `two drafts can exist at once`() {
    val model = model()
    val first = model.addDraft("Docker", docker, local)
    val second = model.addDraft("Docker", docker, local)
    model.setParameters(second, mapOf("context" to "colima"))
    model.setProvider(first, podman)
    model.setName(first, "Podman")

    assertEquals(listOf(first, second), model.rows.map { it.key })
    assertNull(model.firstInvalid())
    val added = model.saveAll().added

    assertEquals(listOf("Podman" to podman, "Docker" to docker), added.map { it.name to it.providerId })
    assertEquals(listOf(emptyMap(), mapOf("context" to "colima")), added.map { it.parameters })
    assertEquals(listOf("id-0", "id-1"), added.map { it.id })
  }

  @Test
  fun `the access environment of a manual draft changes and the parameters stay`() {
    val model = model()
    val draft = model.addDraft("Docker", docker, local)
    model.setParameters(draft, mapOf("context" to "colima"))
    model.setAccessEnvironment(draft, other)
    assertEquals(other, model.row(draft)!!.accessEnvironment)
    assertEquals(mapOf("context" to "colima"), model.row(draft)!!.parameters)
  }

  @Test
  fun `a draft without a name is invalid`() {
    val model = model()
    val draft = model.addDraft("Docker", docker, local)
    model.setName(draft, " ")
    assertEquals(draft, model.firstInvalid())
  }

  @Test
  fun `a removed added candidate is detected again`() {
    val model = model()
    model.onDiscovered(local, docker, found(desktop))
    val draft = model.adopt(EngineRowKey.Detected(desktop))!!
    assertTrue(model.remove(draft))
    assertEquals(listOf(EngineRow.Detected(desktop)), model.rows)
    assertFalse(model.isModified)
  }

  @Test
  fun `the parameter form of Docker round trips`() {
    val keys = DockerParameterEditor.KEYS
    val automatic = keys.formOf(mapOf("context" to "desktop-linux", "host" to "unix:///var/run/docker.sock"))
    assertEquals(CliParameterForm(automatic = true, executable = "", selector = "desktop-linux"), automatic)

    val manual = automatic.copy(automatic = false, executable = "/usr/local/bin/docker", selector = "")
    val parameters = keys.parametersOf(manual, mapOf("context" to "desktop-linux", "host" to "unix:///var/run/docker.sock"))
    assertEquals(mapOf("executable" to "/usr/local/bin/docker", "host" to "unix:///var/run/docker.sock"), parameters)
    assertEquals(manual, keys.formOf(parameters))

    val back = keys.parametersOf(manual.copy(automatic = true), parameters)
    assertEquals(mapOf("host" to "unix:///var/run/docker.sock"), back)
    assertEquals(emptyMap<String, String>(), keys.parametersOf(CliParameterForm(automatic = false, executable = " ", selector = " "), emptyMap()))
  }

  @Test
  fun `the parameter form of Podman round trips`() {
    val keys = PodmanParameterEditor.KEYS
    val manual = keys.formOf(mapOf("executable" to "/opt/podman/bin/podman", "connection" to "podman-machine-default"))
    assertEquals(CliParameterForm(automatic = false, executable = "/opt/podman/bin/podman", selector = "podman-machine-default"), manual)
    assertEquals(mapOf("executable" to "/opt/podman/bin/podman", "connection" to "podman-machine-default"), keys.parametersOf(manual, emptyMap()))

    val automatic = manual.copy(automatic = true, selector = "")
    assertEquals(emptyMap<String, String>(), keys.parametersOf(automatic, mapOf("executable" to "/opt/podman/bin/podman")))
    assertEquals(CliParameterForm(automatic = true, executable = "", selector = ""), keys.formOf(emptyMap()))
  }

  /** A model whose drafts get the IDs `id-0`, `id-1`, and so on. */
  private fun model(): EngineSettingsModel {
    var next = 0
    return EngineSettingsModel { "id-${next++}" }
  }

  /** Takes the changes as a store would save them: the saved rows, then the new connections. Returns the changes. */
  private fun EngineSettingsModel.saveAll(): EngineConnectionChanges {
    val changes = changes()
    onSaved(rows.filterIsInstance<EngineRow.Saved>().map { it.connection } + changes.added)
    return changes
  }

  /** Starts the discovery in the local environment and gives each event to [model]. */
  private suspend fun EngineDiscovery.startInto(model: EngineSettingsModel, providerIds: List<String>) {
    val mutex = Mutex()
    mutex.withLock {
      start(local, providerIds, model::onDiscoveryStarted) { environment, providerId, result ->
        mutex.withLock { model.onDiscovered(environment, providerId, result) }
      }
    }
  }

  private fun saved(id: String, name: String, providerId: String, parameters: Map<String, String>): EngineConnectionDto =
    EngineConnectionDto(id, name, providerId, local, parameters)

  private fun found(vararg candidates: EngineCandidateDto): EngineDiscoveryDto = EngineDiscoveryDto(candidates.toList(), null)

  private fun problem(problem: EngineProblemDto): EngineDiscoveryDto = EngineDiscoveryDto(emptyList(), problem)

  private fun failed(exitCode: Int?, line: String): String =
    if (exitCode == null) ContainerEngineSettingsBundle.message("problem.cli.failed.output", line)
    else ContainerEngineSettingsBundle.message("problem.cli.failed.exit.code.output", exitCode.toString(), line)
}

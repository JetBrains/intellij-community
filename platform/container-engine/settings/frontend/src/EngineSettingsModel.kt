// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.containerEngine.settings.shared.AccessEnvironmentDto
import com.intellij.platform.containerEngine.settings.shared.EngineCandidateDto
import com.intellij.platform.containerEngine.settings.shared.EngineConnectionChangesDto
import com.intellij.platform.containerEngine.settings.shared.EngineConnectionDto
import com.intellij.platform.containerEngine.settings.shared.EngineDiscoveryDto
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import java.util.UUID

/** The identity of one row of the settings page. It stays the same while the user edits the row. */
internal sealed interface EngineRowKey {
  data class Saved(val id: @NonNls String) : EngineRowKey

  data class Draft(val serial: Int) : EngineRowKey

  data class Detected(val candidate: EngineCandidateDto) : EngineRowKey
}

/** One row of the connection list of the settings page. */
internal sealed interface EngineRow {
  val key: EngineRowKey
  val name: @NlsSafe String
  val providerId: @NonNls String
  val accessEnvironment: AccessEnvironmentDto
  val parameters: Map<String, String>

  /** A saved connection, with the edits of the page. */
  data class Saved(val connection: EngineConnectionDto) : EngineRow {
    override val key: EngineRowKey.Saved get() = EngineRowKey.Saved(connection.id)
    override val name: String get() = connection.name
    override val providerId: String get() = connection.providerId
    override val accessEnvironment: AccessEnvironmentDto get() = connection.accessEnvironment
    override val parameters: Map<String, String> get() = connection.parameters
  }

  /**
   * An unsaved draft.
   *
   * @property candidate the detected candidate that the user added, or null for a manual draft.
   * The user can change the access environment and the engine provider of a manual draft only.
   */
  data class Draft(
    override val key: EngineRowKey.Draft,
    override val name: @NlsSafe String,
    override val providerId: String,
    override val accessEnvironment: AccessEnvironmentDto,
    override val parameters: Map<String, String>,
    val candidate: EngineCandidateDto?,
  ) : EngineRow

  /** A detected candidate. It is not part of the configuration. */
  data class Detected(val candidate: EngineCandidateDto) : EngineRow {
    override val key: EngineRowKey.Detected get() = EngineRowKey.Detected(candidate)
    override val name: String get() = candidate.name
    override val providerId: String get() = candidate.providerId
    override val accessEnvironment: AccessEnvironmentDto get() = candidate.accessEnvironment
    override val parameters: Map<String, String> get() = candidate.parameters
  }
}

/**
 * A provider whose discovery in [accessEnvironment] did not succeed.
 *
 * @property reason the localized text of the problem. See [problemText].
 */
internal data class DiscoveryProblem(val accessEnvironment: AccessEnvironmentDto, val providerId: @NonNls String, val reason: @Nls String)

private data class DiscoveryKey(val accessEnvironment: AccessEnvironmentDto, val providerId: String)

/**
 * The changes that [EngineSettingsModel.changes] gives to the store, in this order: the removals, the updates, then the new connections.
 *
 * @property savedKeys the key of the saved connection for the key of each draft.
 */
internal data class EngineConnectionChanges(
  val removed: List<String>,
  val updated: List<EngineConnectionDto>,
  val added: List<EngineConnectionDto>,
  val savedKeys: Map<EngineRowKey, EngineRowKey>,
) {
  fun toDto(): EngineConnectionChangesDto = EngineConnectionChangesDto(removed, updated, added)
}

/**
 * The state of the Container Engines settings page, without Swing.
 *
 * The rows come in this order: the saved connections, the manual drafts, then the candidates of discovery.
 * Among the candidates of one provider, the default of the tool comes first. See [EngineCandidateDto.isToolDefault].
 * A candidate that the user added stays in its place as a draft.
 * A candidate that equals a saved connection is not shown. Equal means the same provider, access environment and parameters.
 *
 * The model starts with no saved connections. [load] gives it the saved connections of the store.
 * Discovery never makes the page modified. [changes] gives the changes for the store, and the changes stay until [onSaved] or [reset].
 * The model also keeps the state of each discovery: [isDiscovering] and [discoveryProblems].
 * The model is not thread-safe. The page calls it on the UI thread only.
 */
internal class EngineSettingsModel(private val newId: () -> String = { UUID.randomUUID().toString() }) {
  private var saved: List<EngineConnectionDto> = emptyList()
  private val edits = LinkedHashMap<String, EngineConnectionDto>()
  private val removed = LinkedHashSet<String>()
  private val drafts = ArrayList<EngineRow.Draft>()
  private val discovered = LinkedHashMap<AccessEnvironmentDto, LinkedHashMap<String, List<EngineCandidateDto>>>()
  private val running = LinkedHashSet<DiscoveryKey>()
  private val problems = LinkedHashMap<DiscoveryKey, @Nls String>()
  private var nextSerial = 0

  val rows: List<EngineRow>
    get() = buildList {
      for (connection in saved) {
        if (connection.id !in removed) add(EngineRow.Saved(edits[connection.id] ?: connection))
      }
      drafts.filter { it.candidate == null }.forEach(::add)
      val adopted = drafts.filter { it.candidate != null }.associateBy { it.candidate }
      val shown = HashSet<EngineCandidateDto>()
      for (candidate in candidates()) {
        if (!shown.add(candidate)) continue
        val draft = adopted[candidate]
        when {
          draft != null -> add(draft)
          !isSaved(candidate) -> add(EngineRow.Detected(candidate))
        }
      }
      adopted.filterKeys { it !in shown }.values.forEach(::add)
    }

  val isModified: Boolean
    get() = removed.isNotEmpty() || drafts.isNotEmpty() || edits.isNotEmpty()

  /** True while the discovery of a provider runs. */
  val isDiscovering: Boolean
    get() = running.isNotEmpty()

  /** The last discovery of each provider and access environment that did not succeed, in the order of their first problem. */
  val discoveryProblems: List<DiscoveryProblem>
    get() = problems.map { (key, reason) -> DiscoveryProblem(key.accessEnvironment, key.providerId, reason) }

  fun row(key: EngineRowKey): EngineRow? = rows.firstOrNull { it.key == key }

  /**
   * Returns the grey tag after the name of [row], or null when the row has no tag.
   *
   * [toolName] is the name of the tool of the provider of [row], for example `docker`.
   * A row that the tool uses by default gets the name of the tool in its tag.
   * A saved connection or a draft is the default of the tool when it equals a candidate with [EngineCandidateDto.isToolDefault].
   * Without [toolName], the tag does not tell the default of the tool.
   */
  fun tag(row: EngineRow, toolName: @NlsSafe String?): @Nls String? {
    val defaultOf = toolName?.takeIf { isToolDefault(row) }
    return when (row) {
      is EngineRow.Saved -> defaultOf?.let { ContainerEngineSettingsBundle.message("row.tool.default", it) }
      is EngineRow.Draft ->
        if (defaultOf == null) ContainerEngineSettingsBundle.message("row.not.saved")
        else ContainerEngineSettingsBundle.message("row.not.saved.tool.default", defaultOf)
      is EngineRow.Detected ->
        if (defaultOf == null) ContainerEngineSettingsBundle.message("row.detected")
        else ContainerEngineSettingsBundle.message("row.detected.tool.default", defaultOf)
    }
  }

  /** Marks the discovery of [providerId] in [accessEnvironment] as running. */
  fun onDiscoveryStarted(accessEnvironment: AccessEnvironmentDto, providerId: String) {
    running += DiscoveryKey(accessEnvironment, providerId)
  }

  /**
   * Replaces the candidates that [providerId] found in [accessEnvironment] and ends the running state of that discovery.
   *
   * A result with a problem replaces the problem of that discovery. A result without a problem removes it.
   */
  fun onDiscovered(accessEnvironment: AccessEnvironmentDto, providerId: String, result: EngineDiscoveryDto) {
    val key = DiscoveryKey(accessEnvironment, providerId)
    running -= key
    discovered.getOrPut(accessEnvironment) { LinkedHashMap() }[providerId] = result.candidates.sortedByDescending { it.isToolDefault }
    val problem = result.problem
    if (problem == null) problems.remove(key) else problems[key] = problemText(problem)
  }

  fun addDraft(name: @NlsSafe String, providerId: String, accessEnvironment: AccessEnvironmentDto): EngineRowKey.Draft {
    val draft = EngineRow.Draft(EngineRowKey.Draft(nextSerial++), name, providerId, accessEnvironment, emptyMap(), candidate = null)
    drafts += draft
    return draft.key
  }

  /** Turns a detected candidate into a draft in its place. Returns null when [key] is not a detected row. */
  fun adopt(key: EngineRowKey.Detected): EngineRowKey.Draft? {
    if (row(key) == null) return null
    val candidate = key.candidate
    val draft = EngineRow.Draft(EngineRowKey.Draft(nextSerial++), candidate.name, candidate.providerId, candidate.accessEnvironment,
                                candidate.parameters, candidate)
    drafts += draft
    return draft.key
  }

  /**
   * Removes a draft, or marks a saved connection for removal on the next save. A removed added candidate becomes detected again.
   *
   * @return false for a detected row and for an unknown key.
   */
  fun remove(key: EngineRowKey): Boolean = when (key) {
    is EngineRowKey.Saved -> saved.any { it.id == key.id } && removed.add(key.id)
    is EngineRowKey.Draft -> drafts.removeIf { it.key == key }
    is EngineRowKey.Detected -> false
  }

  fun setName(key: EngineRowKey, name: @NlsSafe String) {
    editSaved(key) { it.copy(name = name) }
    editDraft(key) { it.copy(name = name) }
  }

  fun setParameters(key: EngineRowKey, parameters: Map<String, String>) {
    editSaved(key) { it.copy(parameters = parameters) }
    editDraft(key) { it.copy(parameters = parameters) }
  }

  /** Changes the access environment of a manual draft. The parameters stay. */
  fun setAccessEnvironment(key: EngineRowKey, accessEnvironment: AccessEnvironmentDto) {
    editDraft(key) { if (it.candidate == null) it.copy(accessEnvironment = accessEnvironment) else it }
  }

  /** Changes the engine provider of a manual draft. The parameters of the old provider go away. */
  fun setProvider(key: EngineRowKey, providerId: String) {
    editDraft(key) { if (it.candidate == null && it.providerId != providerId) it.copy(providerId = providerId, parameters = emptyMap()) else it }
  }

  /** Returns the key of the first row that the page cannot save, because its name is blank. */
  fun firstInvalid(): EngineRowKey? = rows.firstOrNull { row ->
    when (row) {
      is EngineRow.Saved, is EngineRow.Draft -> row.name.isBlank()
      is EngineRow.Detected -> false
    }
  }?.key

  /**
   * Replaces the saved connections with [connections], the saved connections of the store.
   * An edit or a removal of a connection that is not in [connections] goes away. The other changes stay.
   */
  fun load(connections: List<EngineConnectionDto>) {
    saved = connections
    val ids = connections.mapTo(HashSet()) { it.id }
    edits.keys.retainAll(ids)
    removed.retainAll(ids)
  }

  /**
   * Returns the changes for the store: the removals, then the edits of saved connections, then the drafts in the row order.
   * Each draft gets a new ID. The function does not change the model.
   */
  fun changes(): EngineConnectionChanges {
    val updated = edits.values.filter { it.id !in removed }
    val added = ArrayList<EngineConnectionDto>()
    val savedKeys = HashMap<EngineRowKey, EngineRowKey>()
    for (row in rows) {
      when (row) {
        is EngineRow.Draft -> {
          val connection = EngineConnectionDto(newId(), row.name, row.providerId, row.accessEnvironment, row.parameters)
          added += connection
          savedKeys[row.key] = EngineRowKey.Saved(connection.id)
        }
        is EngineRow.Saved, is EngineRow.Detected -> Unit
      }
    }
    return EngineConnectionChanges(removed.toList(), updated, added, savedKeys)
  }

  /** Drops the changes and replaces the saved connections with [connections], the saved connections of the store after a save. */
  fun onSaved(connections: List<EngineConnectionDto>) {
    saved = connections
    reset()
  }

  /** Drops the changes. A manual draft goes away, and an added candidate becomes detected again. The candidates stay. */
  fun reset() {
    edits.clear()
    removed.clear()
    drafts.clear()
  }

  private fun candidates(): Sequence<EngineCandidateDto> =
    discovered.values.asSequence().flatMap { byProvider -> byProvider.values.asSequence().flatten() }

  private fun isToolDefault(row: EngineRow): Boolean = when (row) {
    is EngineRow.Detected -> row.candidate.isToolDefault
    is EngineRow.Saved, is EngineRow.Draft -> candidates().any {
      it.isToolDefault &&
      it.providerId == row.providerId &&
      it.accessEnvironment == row.accessEnvironment &&
      it.parameters == row.parameters
    }
  }

  private fun isSaved(candidate: EngineCandidateDto): Boolean = saved.any {
    it.id !in removed &&
    it.providerId == candidate.providerId &&
    it.accessEnvironment == candidate.accessEnvironment &&
    it.parameters == candidate.parameters
  }

  private fun editSaved(key: EngineRowKey, change: (EngineConnectionDto) -> EngineConnectionDto) {
    if (key !is EngineRowKey.Saved) return
    val original = saved.firstOrNull { it.id == key.id } ?: return
    val edited = change(edits[key.id] ?: original)
    if (edited == original) edits.remove(key.id) else edits[key.id] = edited
  }

  private fun editDraft(key: EngineRowKey, change: (EngineRow.Draft) -> EngineRow.Draft) {
    if (key !is EngineRowKey.Draft) return
    val index = drafts.indexOfFirst { it.key == key }
    if (index >= 0) drafts[index] = change(drafts[index])
  }
}

/** Returns [selected] when [rows] has it, else the key of the first row, or null when [rows] is empty. */
internal fun defaultSelection(rows: List<EngineRow>, selected: EngineRowKey?): EngineRowKey? =
  selected?.takeIf { key -> rows.any { it.key == key } } ?: rows.firstOrNull()?.key

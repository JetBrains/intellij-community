// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.containerEngine.EngineCandidate
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.eel.EelDescriptor
import org.jetbrains.annotations.Nls

/** The identity of one row of the settings page. It stays the same while the user edits the row. */
internal sealed interface EngineRowKey {
  data class Saved(val id: EngineConnectionId) : EngineRowKey

  data class Draft(val serial: Int) : EngineRowKey

  data class Detected(val candidate: EngineCandidate) : EngineRowKey
}

/** One row of the connection list of the settings page. */
internal sealed interface EngineRow {
  val key: EngineRowKey
  val name: @NlsSafe String
  val providerId: EngineProviderId
  val accessEnvironment: EelDescriptor
  val parameters: Map<String, String>

  /** A saved connection, with the edits of the page. */
  data class Saved(val connection: EngineConnection) : EngineRow {
    override val key: EngineRowKey.Saved get() = EngineRowKey.Saved(connection.id)
    override val name: String get() = connection.name
    override val providerId: EngineProviderId get() = connection.providerId
    override val accessEnvironment: EelDescriptor get() = connection.accessEnvironment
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
    override val providerId: EngineProviderId,
    override val accessEnvironment: EelDescriptor,
    override val parameters: Map<String, String>,
    val candidate: EngineCandidate?,
  ) : EngineRow

  /** A detected candidate. It is not part of the configuration. */
  data class Detected(val candidate: EngineCandidate) : EngineRow {
    override val key: EngineRowKey.Detected get() = EngineRowKey.Detected(candidate)
    override val name: String get() = candidate.name
    override val providerId: EngineProviderId get() = candidate.providerId
    override val accessEnvironment: EelDescriptor get() = candidate.accessEnvironment
    override val parameters: Map<String, String> get() = candidate.parameters
  }
}

/**
 * A provider whose discovery in [accessEnvironment] did not succeed.
 *
 * @property reason the localized reason of [problemReason].
 */
internal data class DiscoveryProblem(val accessEnvironment: EelDescriptor, val providerId: EngineProviderId, val reason: @Nls String)

private data class DiscoveryKey(val accessEnvironment: EelDescriptor, val providerId: EngineProviderId)

/**
 * The state of the Container Engines settings page, without Swing.
 *
 * The rows come in this order: the saved connections, the manual drafts, then the candidates of discovery.
 * A candidate that the user added stays in its place as a draft.
 * A candidate that equals a saved connection is not shown. Equal means the same provider, access environment and parameters.
 *
 * Discovery never makes the page modified. [apply] writes the changes to [store], and [reset] drops them.
 * The model also keeps the state of each discovery: [isDiscovering] and [discoveryProblems].
 * The model is not thread-safe. The page calls it on the UI thread only.
 */
internal class EngineSettingsModel(private val store: MutableEngineConnectionList) {
  private var saved: List<EngineConnection> = store.connections.value
  private val edits = LinkedHashMap<EngineConnectionId, EngineConnection>()
  private val removed = LinkedHashSet<EngineConnectionId>()
  private val drafts = ArrayList<EngineRow.Draft>()
  private val discovered = LinkedHashMap<EelDescriptor, LinkedHashMap<EngineProviderId, List<EngineCandidate>>>()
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
      val shown = HashSet<EngineCandidate>()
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

  /** Marks the discovery of [providerId] in [accessEnvironment] as running. */
  fun onDiscoveryStarted(accessEnvironment: EelDescriptor, providerId: EngineProviderId) {
    running += DiscoveryKey(accessEnvironment, providerId)
  }

  /**
   * Replaces the candidates that [providerId] found in [accessEnvironment] and ends the running state of that discovery.
   *
   * A result that is not a success gives no candidates. A result with a reason of [problemReason] replaces the problem of that discovery.
   * Each other result removes it.
   */
  fun onDiscovered(accessEnvironment: EelDescriptor, providerId: EngineProviderId, result: EngineResult<List<EngineCandidate>>) {
    val key = DiscoveryKey(accessEnvironment, providerId)
    running -= key
    val candidates = when (result) {
      is EngineResult.Success -> result.value
      is EngineResult.Unsupported, is EngineResult.MissingPrerequisite, is EngineResult.MissingContainer,
      is EngineResult.Failure,
      -> emptyList()
    }
    discovered.getOrPut(accessEnvironment) { LinkedHashMap() }[providerId] = candidates
    val reason = problemReason(result)
    if (reason == null) problems.remove(key) else problems[key] = reason
  }

  fun addDraft(name: @NlsSafe String, providerId: EngineProviderId, accessEnvironment: EelDescriptor): EngineRowKey.Draft {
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
   * Removes a draft, or marks a saved connection for removal on [apply]. A removed added candidate becomes detected again.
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
  fun setAccessEnvironment(key: EngineRowKey, accessEnvironment: EelDescriptor) {
    editDraft(key) { if (it.candidate == null) it.copy(accessEnvironment = accessEnvironment) else it }
  }

  /** Changes the engine provider of a manual draft. The parameters of the old provider go away. */
  fun setProvider(key: EngineRowKey, providerId: EngineProviderId) {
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
   * Writes the changes to the store: the removals, then the edits of saved connections, then the drafts in the row order.
   * Then the model reads the store again.
   *
   * @return the key of the saved connection for the key of each draft.
   */
  fun apply(): Map<EngineRowKey, EngineRowKey> {
    removed.forEach { store.remove(it) }
    edits.values.filter { it.id !in removed }.forEach { store.replace(it) }
    val savedKeys = HashMap<EngineRowKey, EngineRowKey>()
    for (row in rows) {
      when (row) {
        is EngineRow.Draft -> {
          val connection = store.add(row.name, row.providerId, row.accessEnvironment, row.parameters)
          savedKeys[row.key] = EngineRowKey.Saved(connection.id)
        }
        is EngineRow.Saved, is EngineRow.Detected -> Unit
      }
    }
    reset()
    return savedKeys
  }

  /** Drops the changes. A manual draft goes away, and an added candidate becomes detected again. The candidates stay. */
  fun reset() {
    saved = store.connections.value
    edits.clear()
    removed.clear()
    drafts.clear()
  }

  private fun candidates(): Sequence<EngineCandidate> =
    discovered.values.asSequence().flatMap { byProvider -> byProvider.values.asSequence().flatten() }

  private fun isSaved(candidate: EngineCandidate): Boolean = saved.any {
    it.id !in removed &&
    it.providerId == candidate.providerId &&
    it.accessEnvironment == candidate.accessEnvironment &&
    it.parameters == candidate.parameters
  }

  private fun editSaved(key: EngineRowKey, change: (EngineConnection) -> EngineConnection) {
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

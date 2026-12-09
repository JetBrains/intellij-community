// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.podman.PODMAN_PROVIDER_ID
import com.intellij.platform.containerEngine.settings.shared.EngineSettingsDto
import com.intellij.platform.containerEngine.settings.shared.EngineStatusDto
import com.intellij.platform.containerEngine.settings.shared.normalizeCliPath
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.PropertyKey

/** Returns true when a path field with [text] holds no path and the `PATH` has no CLI [detected]. The IDE finds no CLI then. */
internal fun isCliPathMissing(text: String, detected: String?): Boolean = detected == null && normalizeCliPath(text).isEmpty()

/**
 * Returns the custom path to save for a path field with [text], or null when [text] is blank or is the [detected] path.
 * The path is the [normalizeCliPath] of [text].
 */
internal fun customExecutableToSave(text: String, detected: String?): String? =
  normalizeCliPath(text).takeIf { it.isNotEmpty() && it != detected }

/**
 * The texts of the context list of one engine.
 *
 * @property hint the hint under the list, or null for an engine that has no hint.
 * @property empty the text of an empty list of an engine that answered, or null for an engine that has no such text.
 * @property current the marker of the current row. Podman calls the current system connection "default".
 */
internal data class ContextTexts(val title: @Nls String, val hint: @Nls String?, val empty: @Nls String?, val current: @Nls String)

/** Returns the texts of the contexts of the engine provider [providerId]. Podman has system connections, and Docker has contexts. */
internal fun contextTexts(providerId: @NonNls String): ContextTexts =
  when (providerId) {
    PODMAN_PROVIDER_ID.value -> ContextTexts(
      ContainerEngineSettingsBundle.message("detail.contexts.title.podman"),
      commandHint("detail.contexts.hint.podman", "podman system connection default <name>"),
      ContainerEngineSettingsBundle.message("detail.contexts.empty.podman"),
      ContainerEngineSettingsBundle.message("detail.contexts.current.podman"),
    )
    DOCKER_PROVIDER_ID.value -> ContextTexts(
      ContainerEngineSettingsBundle.message("detail.contexts.title"),
      commandHint("detail.contexts.hint.docker", "docker context use <name>"),
      null,
      ContainerEngineSettingsBundle.message("detail.contexts.current"),
    )
    else -> ContextTexts(
      ContainerEngineSettingsBundle.message("detail.contexts.title"), null, null,
      ContainerEngineSettingsBundle.message("detail.contexts.current"),
    )
  }

/**
 * Returns the HTML of the message [key] with the escaped [command] as its argument.
 * The bundle value must not hold an HTML entity.
 */
private fun commandHint(
  key: @PropertyKey(resourceBundle = CONTAINER_ENGINE_SETTINGS_BUNDLE) String,
  command: @NonNls String,
): @Nls String = ContainerEngineSettingsBundle.message(key, HtmlChunk.text(command).toString())

/**
 * Returns the text of the status line. A null [status] is an inspection that did not end.
 * A failed engine shows the cause sentence of its problem.
 */
internal fun statusText(status: EngineStatusDto?): @Nls String =
  when (status) {
    null -> ContainerEngineSettingsBundle.message("status.checking")
    is EngineStatusDto.CliNotFound -> ContainerEngineSettingsBundle.message("row.cli.not.found")
    is EngineStatusDto.Connected -> ContainerEngineSettingsBundle.message("status.containers", status.containerCount)
    is EngineStatusDto.CannotConnect -> problemTitle(status.problem)
  }

/**
 * The edits of the settings page: the check box "Detect the CLI automatically" and the text of the CLI path field of each engine.
 *
 * The model keeps the saved paths and the paths that the inspections detected. An engine that the user did not edit keeps its saved path.
 * The check box of an engine is on when the engine has no saved path. A path that the user types stays while the check box is on.
 * The field shows the detected path while the check box is on, and the page saves no path for that engine.
 * The model holds no Swing state, and the UI thread calls it.
 */
internal class EngineSettingsModel {
  private var engines: List<EngineSettingsDto> = emptyList()
  private val edits = HashMap<String, String>()
  private val autoDetectEdits = HashMap<String, Boolean>()
  private val detected = HashMap<String, String?>()

  /** The engines of the page in the shown order. */
  val rows: List<EngineSettingsDto> get() = engines

  /** Replaces the engines with [engines] and drops each edit. The detected paths stay. */
  fun load(engines: List<EngineSettingsDto>) {
    this.engines = engines
    dropEdits()
  }

  fun row(providerId: String): EngineSettingsDto? = engines.firstOrNull { it.providerId == providerId }

  /** Returns the path that the `PATH` has for [providerId], or null when it has none or no inspection ended. */
  fun detectedExecutable(providerId: String): String? = detected[providerId]

  /** Sets the path that the inspection of [providerId] found. */
  fun onInspected(providerId: String, detectedExecutable: String?) {
    detected[providerId] = detectedExecutable
  }

  /** Returns true when the check box "Detect the CLI automatically" of [providerId] is on. */
  fun isAutoDetect(providerId: String): Boolean = autoDetectEdits[providerId] ?: (row(providerId)?.customExecutable == null)

  /** Records that the user set the check box of [providerId] to [value]. Returns false when the check box has that value already. */
  fun setAutoDetect(providerId: String, value: Boolean): Boolean {
    if (value == isAutoDetect(providerId)) return false
    autoDetectEdits[providerId] = value
    return true
  }

  /**
   * Returns the text of the path field of [providerId].
   * It is the detected path while the check box is on, else the edit, else the saved path, else the detected path, else an empty text.
   */
  fun text(providerId: String): String =
    if (isAutoDetect(providerId)) detected[providerId].orEmpty()
    else edits[providerId] ?: row(providerId)?.customExecutable ?: detected[providerId].orEmpty()

  /** Records that the user changed the field of [providerId] to [text]. Returns false when [text] is the shown text already. */
  fun setText(providerId: String, text: String): Boolean {
    if (text == text(providerId)) return false
    edits[providerId] = text
    return true
  }

  /**
   * Returns the custom path of [providerId] as the page would save it now, or null when it has none.
   * An engine with the check box on has none. A path that equals the detected path is not a custom path.
   */
  fun customExecutable(providerId: String): String? =
    if (isAutoDetect(providerId)) null else customExecutableToSave(text(providerId), detected[providerId])

  /**
   * True when a save would change what the user sees.
   * The saved path is read like the edited text, so a saved path that equals the detected path is no modification without an edit.
   * The next save with a real change drops it.
   * An engine with a saved path and the check box turned on is modified, also when the saved path equals the detected path.
   */
  val isModified: Boolean
    get() = engines.any {
      customExecutable(it.providerId) != savedCustomExecutable(it) || (isAutoDetect(it.providerId) && it.customExecutable != null)
    }

  private fun savedCustomExecutable(engine: EngineSettingsDto): String? =
    engine.customExecutable?.let { customExecutableToSave(it, detected[engine.providerId]) }

  /** Returns the whole map to save: the custom path for the ID of each engine that has one. */
  fun customExecutables(): Map<String, String> =
    engines.mapNotNull { engine -> customExecutable(engine.providerId)?.let { engine.providerId to it } }.toMap()

  /**
   * Takes [customExecutables] as the saved paths and drops each edit.
   * An engine with the check box off keeps it off, also when its path equals the detected path and the page saved none.
   */
  fun onSaved(customExecutables: Map<String, String>) {
    val manual = engines.filterNot { isAutoDetect(it.providerId) }.map { it.providerId }
    engines = engines.map { it.copy(customExecutable = customExecutables[it.providerId]) }
    dropEdits()
    for (providerId in manual) setAutoDetect(providerId, false)
  }

  /** Drops each edit. */
  fun reset() {
    dropEdits()
  }

  private fun dropEdits() {
    edits.clear()
    autoDetectEdits.clear()
  }
}

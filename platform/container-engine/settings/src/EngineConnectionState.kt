// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineConnectionKeys
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelPathBoundDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XCollection
import com.intellij.util.xmlb.annotations.XMap
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * The saved state of [EngineConnectionStore].
 *
 * The fields are `var`, because the deserializer sets them. Code changes the state only with `copy`.
 */
internal data class EngineConnectionStoreState(
  @XCollection(style = XCollection.Style.v2)
  @JvmField var connections: List<SavedEngineConnection> = emptyList(),
)

/**
 * The saved form of one [EngineConnection].
 *
 * [rootPath] is the [EelPathBoundDescriptor.rootPath] of the access environment.
 * It is null for [LocalEelDescriptor], so the file has no `rootPath` attribute for a local connection.
 */
@Tag("connection")
internal data class SavedEngineConnection(
  @Attribute
  @JvmField var id: String = "",
  @Attribute
  @JvmField var name: String = "",
  @Attribute
  @JvmField var providerId: String = "",
  @Attribute
  @JvmField var rootPath: String? = null,
  @XMap(propertyElementName = "parameters", entryTagName = "parameter", keyAttributeName = "name", valueAttributeName = "value")
  @JvmField var parameters: Map<String, String> = emptyMap(),
)

/**
 * Returns the saved form of this connection.
 *
 * @throws IllegalArgumentException when the access environment is neither [LocalEelDescriptor] nor an [EelPathBoundDescriptor].
 * The store cannot restore such an environment without I/O, so it does not save it.
 */
internal fun EngineConnection.toSaved(): SavedEngineConnection = SavedEngineConnection(
  id = id.value,
  name = name,
  providerId = providerId.value,
  rootPath = savedRootPath(accessEnvironment),
  parameters = parameters,
)

/** Returns true when the store can save [accessEnvironment]: it is [LocalEelDescriptor] or an [EelPathBoundDescriptor]. */
internal fun canSave(accessEnvironment: EelDescriptor): Boolean =
  accessEnvironment == LocalEelDescriptor || accessEnvironment is EelPathBoundDescriptor

/**
 * Returns the saved root path of [accessEnvironment], or null for [LocalEelDescriptor].
 *
 * @throws IllegalArgumentException when the store cannot save [accessEnvironment]. See [canSave].
 */
internal fun savedRootPath(accessEnvironment: EelDescriptor): String? = when {
  accessEnvironment == LocalEelDescriptor -> null
  accessEnvironment is EelPathBoundDescriptor -> EngineConnectionKeys.rootPathOf(accessEnvironment)
  else -> throw IllegalArgumentException("The access environment $accessEnvironment has no root path, so the store cannot save it")
}

/**
 * Returns the connection of this saved form, or null when this IDE cannot restore it.
 *
 * The lookup does no I/O. A saved root path that is not valid on this OS, or that resolves to [LocalEelDescriptor], gives null.
 * The function never converts a saved non-local environment to a local one.
 */
internal fun SavedEngineConnection.toConnectionOrNull(): EngineConnection? {
  if (id.isEmpty() || providerId.isEmpty()) return null
  val accessEnvironment = restoreAccessEnvironment(rootPath) ?: return null
  return EngineConnection(
    id = EngineConnectionId(id),
    name = name,
    providerId = EngineProviderId(providerId),
    accessEnvironment = accessEnvironment,
    parameters = parameters,
  )
}

/**
 * Returns the access environment of a saved root path, or null when this IDE cannot restore it.
 * A null [rootPath] gives [LocalEelDescriptor].
 * See [toConnectionOrNull].
 */
internal fun restoreAccessEnvironment(rootPath: String?): EelDescriptor? {
  if (rootPath == null) return LocalEelDescriptor
  val path = try {
    Path.of(rootPath)
  }
  catch (_: InvalidPathException) {
    return null
  }
  val descriptor = path.getEelDescriptor()
  return if (descriptor == LocalEelDescriptor) null else descriptor
}

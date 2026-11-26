// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.jsonSchema.impl

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.annotations.ApiStatus

/**
 * Gives a cached top-level value of a JSON file from an index.
 * The value is `null` when no index has the value.
 */
@ApiStatus.Internal
interface JsonSchemaFileValuesIndexReader {
  fun getCachedValue(project: Project, file: VirtualFile, requestedKey: String): String?

  companion object {
    @JvmField
    val EP_NAME: ExtensionPointName<JsonSchemaFileValuesIndexReader> =
      ExtensionPointName.create("com.intellij.json.schemaFileValuesIndexReader")

    @JvmStatic
    fun findCachedValue(project: Project, file: VirtualFile, requestedKey: String): String? {
      return EP_NAME.extensionList.firstNotNullOfOrNull { it.getCachedValue(project, file, requestedKey) }
    }
  }
}

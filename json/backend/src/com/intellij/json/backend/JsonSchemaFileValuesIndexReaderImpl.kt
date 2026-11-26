// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.json.backend

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.jetbrains.jsonSchema.impl.JsonSchemaFileValuesIndex
import com.jetbrains.jsonSchema.impl.JsonSchemaFileValuesIndexReader
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
class JsonSchemaFileValuesIndexReaderImpl : JsonSchemaFileValuesIndexReader {
  override fun getCachedValue(project: Project, file: VirtualFile, requestedKey: String): String? {
    return JsonSchemaFileValuesIndex.getCachedValue(project, file, requestedKey)
  }
}

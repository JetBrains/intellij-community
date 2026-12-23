// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.json.polySymbols.context

import com.intellij.openapi.project.Project
import com.intellij.polySymbols.context.PolyContextChangeListener
import com.jetbrains.jsonSchema.JSON_SCHEMA_CHANGED

/**
 * Drops the schema that the JSON plugin cached for a context file, because the known names can change with the context.
 */
internal class PolyContextJsonSchemaChangeListener(private val project: Project) : PolyContextChangeListener {
  override fun contextMayHaveChanged() {
    project.messageBus.syncPublisher(JSON_SCHEMA_CHANGED).run()
  }
}

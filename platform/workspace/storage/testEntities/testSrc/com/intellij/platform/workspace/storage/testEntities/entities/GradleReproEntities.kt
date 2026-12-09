// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.testEntities.entities

import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.workspace.storage.SymbolicEntityId
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityWithSymbolicId
import com.intellij.platform.workspace.storage.annotations.Parent

data class ParentSymbolicId(val name: String) : SymbolicEntityId<ParentWithSymbolicId> {
  override val presentableName: String
    get() = name
}

interface ParentWithSymbolicId : WorkspaceEntityWithSymbolicId {
  val name: String
  val data: String
  val child: ExtensionChildWithSymbolicId?

  override val symbolicId: ParentSymbolicId
    get() = ParentSymbolicId(name)
}

data class ExtensionChildSymbolicId(val name: @NlsSafe String) : SymbolicEntityId<ExtensionChildWithSymbolicId> {
  override val presentableName: String
    get() = name
}

interface ExtensionChildWithSymbolicId : WorkspaceEntityWithSymbolicId {
  val name: String
  val data: String
  override val symbolicId: ExtensionChildSymbolicId
    get() = ExtensionChildSymbolicId(name)
}

@Parent
val ExtensionChildWithSymbolicId.parent: ParentWithSymbolicId?
  by WorkspaceEntity.extension()
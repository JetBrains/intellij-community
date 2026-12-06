package com.intellij.workspaceModel.test.api

import com.intellij.platform.workspace.storage.WorkspaceEntityWithSymbolicId

interface SimpleSymbolicIdEntity : WorkspaceEntityWithSymbolicId {
  val version: Int
  val name: String
}

// THIS COMMENT SHOULD BE PRESENT IN gen/EntityAModifications.kt; gen/impl/EntityAImpl.kt; gen/impl/MetadataStorage.kt
// BOTH LINES
package com.intellij.workspaceModel.test.api

import com.intellij.platform.workspace.storage.WorkspaceEntity

interface EntityA : WorkspaceEntity {
  val nameA: String
}

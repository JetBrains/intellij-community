// THIS COMMENT SHOULD BE PRESENT IN gen/EntityBModifications.kt; gen/impl/EntityBImpl.kt; 
// NOT IN gen/impl/MetadataStorage.kt
// ALL THREE LINES
package com.intellij.workspaceModel.test.api

import com.intellij.platform.workspace.storage.WorkspaceEntity

interface EntityB : WorkspaceEntity {
  val nameB: String
}

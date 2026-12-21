package com.intellij.workspaceModel.test.api

import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.annotations.Parent

interface SomeEntity : WorkspaceEntity

interface NewEntity : WorkspaceEntity {
  val child: SomeEntity?
}

@Parent
val SomeEntity.extensionParent: NewEntity // non-nullable!
  by WorkspaceEntity.extension()

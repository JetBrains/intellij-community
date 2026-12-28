package com.intellij.workspaceModel.test.api

import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.annotations.Abstract
import com.intellij.platform.workspace.storage.annotations.Parent

@Abstract
interface Base : WorkspaceEntity {
  val children: List<Base>
  @Parent
  val parent: Base?
}

interface A : Base {
  @Parent
  val y: Y?
}

interface B : Base {
  val y: Y?
}

interface Y : WorkspaceEntity {
  val a: A?
  @Parent
  val b: B?
}

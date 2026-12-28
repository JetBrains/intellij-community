package com.intellij.workspaceModel.test.api

import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.annotations.Abstract
import com.intellij.platform.workspace.storage.annotations.Parent

@Abstract
interface BaseA : WorkspaceEntity {
  @Parent
  val c: EntityC?
}

interface SubA : BaseA {
  val b: EntityB?
}

interface EntityB : WorkspaceEntity {
  @Parent
  val a: SubA
  val c: EntityC?
}

interface EntityC : WorkspaceEntity {
  @Parent
  val b: EntityB
  val a: BaseA?
}

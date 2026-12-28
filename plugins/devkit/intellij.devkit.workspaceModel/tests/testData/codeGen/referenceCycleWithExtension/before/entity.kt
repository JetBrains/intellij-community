package com.intellij.workspaceModel.test.api

import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.annotations.Parent

interface EntityA : WorkspaceEntity {
  val b: EntityB?
  @Parent
  val c: EntityC?
}

interface EntityB : WorkspaceEntity {
  @Parent
  val a: EntityA
}

interface EntityC : WorkspaceEntity {
  @Parent
  val b: EntityB
  val a: EntityA?
}

val EntityB.c: EntityC?
  by WorkspaceEntity.extension()

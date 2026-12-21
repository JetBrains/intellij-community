package com.intellij.workspaceModel.test.api

import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.annotations.Abstract
import com.intellij.platform.workspace.storage.annotations.Parent

@Abstract
interface EntityA : WorkspaceEntity {
  val child: EntityB?
}

interface EntityAInheritor : EntityA {
  val child2: EntityB?
}

interface EntityB : WorkspaceEntity {
  @Parent
  val parent1: EntityA

  @Parent
  val parent2: EntityAInheritor
}

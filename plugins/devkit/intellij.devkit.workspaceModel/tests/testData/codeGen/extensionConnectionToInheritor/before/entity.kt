package com.intellij.workspaceModel.test.api

import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.annotations.Abstract
import com.intellij.platform.workspace.storage.annotations.Parent

@Abstract
interface EntityA : WorkspaceEntity {
  @Parent
  val parent: EntityB
}

interface EntityAInheritor1 : EntityA
interface EntityAInheritor2 : EntityA

interface EntityB : WorkspaceEntity {
  val children: List<EntityA>
}

val EntityB.firsts: List<EntityAInheritor1> by WorkspaceEntity.extension()

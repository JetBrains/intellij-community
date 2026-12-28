package com.intellij.workspaceModel.test.api

import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.annotations.Abstract
import com.intellij.platform.workspace.storage.annotations.Parent

@Abstract
interface BaseA : WorkspaceEntity {
  @Parent
  val x: EntityX?
}

interface SubA : BaseA {
  val y: EntityY?
}

interface EntityY : WorkspaceEntity {
  @Parent
  val subA: SubA
  val subB: SubB?
}

@Abstract
interface BaseB : WorkspaceEntity {
  val x: EntityX?
}

interface SubB : BaseB {
  @Parent
  val y: EntityY
}

interface EntityX : WorkspaceEntity {
  val a: BaseA?
  @Parent
  val b: BaseB?
}

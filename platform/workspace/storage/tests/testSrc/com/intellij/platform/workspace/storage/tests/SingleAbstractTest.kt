// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.platform.workspace.storage.tests

import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.testEntities.entities.ChildSingleFirstEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ChildSingleFirstEntityBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.ChildSingleSecondEntity
import com.intellij.platform.workspace.storage.testEntities.entities.MySource
import com.intellij.platform.workspace.storage.testEntities.entities.ParentSingleAbEntity
import com.intellij.platform.workspace.storage.testEntities.entities.modifyParentSingleAbEntity
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SingleAbstractTest {
  @Test
  fun `parent with child`() {
    val entity = ParentSingleAbEntity(MySource) {
      child = ChildSingleFirstEntity("", "ChildData", MySource)
    }

    assertEquals("ChildData", (entity.child as ChildSingleFirstEntityBuilder).firstData)
  }

  @Test
  fun `parent with child and common data`() {
    val entity = ParentSingleAbEntity(MySource) {
      child = ChildSingleFirstEntity("ChildData", "Data", MySource)
    }

    assertEquals("ChildData", (entity.child as ChildSingleFirstEntityBuilder).commonData)
  }

  @Test
  fun `parent with multiple child in builder`() {
    val entity = ParentSingleAbEntity(MySource) {
      child = ChildSingleFirstEntity("ChildData", "Data", MySource)
    }

    val builder = MutableEntityStorage.create()
    builder.addEntity(entity)

    val single = builder.entities(ParentSingleAbEntity::class.java).single()
    assertEquals("Data", (single.child as ChildSingleFirstEntity).firstData)
  }

  @Test
  fun `parent with three child in builder`() {
    val entity = ParentSingleAbEntity(MySource) {
      child = ChildSingleFirstEntity("Data", "ChildData1", MySource)
    }

    val builder = MutableEntityStorage.create()
    builder.addEntity(entity)

    val single = builder.entities(ParentSingleAbEntity::class.java).single()
    assertEquals("ChildData1", (single.child as ChildSingleFirstEntity).firstData)
  }

  @Test
  fun `parent with multiple child in builder and accessing`() {
    val entity = ParentSingleAbEntity(MySource) {
      child = ChildSingleFirstEntity("ChildData1", "FirstData", MySource)
    }

    val builder = MutableEntityStorage.create()
    builder.addEntity(entity)

    assertEquals("ChildData1", entity.child?.commonData)
  }

  @Test
  fun `get parent from the child`() {
    val entity = ParentSingleAbEntity(MySource) {
      child = ChildSingleFirstEntity("Data", "ChildData1", MySource)
    }

    val builder = MutableEntityStorage.create()
    builder.addEntity(entity)

    val single = builder.entities(ChildSingleFirstEntity::class.java).single()
    assertEquals("ChildData1", (single.parentEntity.child as ChildSingleFirstEntity).firstData)
  }

  @Test
  fun `replacing abstract one to one child removes old child`() {
    val builder = MutableEntityStorage.create()
    val parent = builder addEntity ParentSingleAbEntity(MySource) {
      child = ChildSingleFirstEntity("old", "first", MySource)
    }

    builder.modifyParentSingleAbEntity(parent) {
      child = ChildSingleSecondEntity("new", "replacement", MySource)
    }

    assertTrue(builder.entities(ChildSingleFirstEntity::class.java).none())
    val child = builder.entities(ChildSingleSecondEntity::class.java).single()
    assertEquals("replacement", child.secondData)
    assertEquals(child, builder.entities(ParentSingleAbEntity::class.java).single().child)
  }

  @Test
  fun `clearing abstract one to one child removes old child`() {
    val builder = MutableEntityStorage.create()
    val parent = builder addEntity ParentSingleAbEntity(MySource) {
      child = ChildSingleFirstEntity("old", "first", MySource)
    }

    builder.modifyParentSingleAbEntity(parent) {
      child = null
    }

    assertTrue(builder.entities(ChildSingleFirstEntity::class.java).none())
    assertEquals(null, builder.entities(ParentSingleAbEntity::class.java).single().child)
  }
}

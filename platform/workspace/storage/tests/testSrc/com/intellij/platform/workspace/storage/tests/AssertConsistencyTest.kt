// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.tests

import com.intellij.platform.workspace.storage.ConnectionId
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.impl.AbstractEntityStorage
import com.intellij.platform.workspace.storage.impl.MutableEntityStorageImpl
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.asChild
import com.intellij.platform.workspace.storage.impl.asParent
import com.intellij.platform.workspace.storage.impl.assertConsistency
import com.intellij.platform.workspace.storage.testEntities.entities.AssertConsistencyEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ChildAbstractBaseEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ChildFirstEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ChildMultipleEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ChildSecondEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ChildSingleAbstractBaseEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ChildSingleFirstEntity
import com.intellij.platform.workspace.storage.testEntities.entities.MySource
import com.intellij.platform.workspace.storage.testEntities.entities.OoChildEntity
import com.intellij.platform.workspace.storage.testEntities.entities.OoParentEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ParentAbEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ParentMultipleEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ParentSingleAbEntity
import org.junit.jupiter.api.Test
import kotlin.test.assertFailsWith

class AssertConsistencyTest {
  @Test
  fun `check should pass`() {
    val builder = createEmptyBuilder()
    builder addEntity AssertConsistencyEntity(true, MySource)
    (builder.toSnapshot() as AbstractEntityStorage).assertConsistency()
  }

  @Test
  fun `check should fail`() {
    val builder = createEmptyBuilder()
    builder addEntity AssertConsistencyEntity(false, MySource)
    (builder.toSnapshot() as AbstractEntityStorage).assertConsistency()
  }

  @Test
  fun `one to one orphan fails consistency check`() {
    val builder = createEmptyBuilder()
    builder addEntity OoParentEntity("parent", MySource) {
      this.child = OoChildEntity("child", MySource)
    }
    val parent = builder.entities(OoParentEntity::class.java).single()
    val child = builder.entities(OoChildEntity::class.java).single()

    removeParentReference(builder, ONE_TO_ONE_CONNECTION_ID, parent, child)

    assertFailsWith<AssertionError> {
      (builder.toSnapshot() as AbstractEntityStorage).assertConsistency()
    }
  }

  @Test
  fun `one to many orphan fails consistency check`() {
    val builder = createEmptyBuilder()
    builder addEntity ParentMultipleEntity("parent", MySource) {
      children = listOf(ChildMultipleEntity("child", MySource))
    }
    val parent = builder.entities(ParentMultipleEntity::class.java).single()
    val child = builder.entities(ChildMultipleEntity::class.java).single()

    removeParentReference(builder, ONE_TO_MANY_CONNECTION_ID, parent, child)

    assertFailsWith<AssertionError> {
      (builder.toSnapshot() as AbstractEntityStorage).assertConsistency()
    }
  }

  @Test
  fun `abstract many orphan fails when another child of the same type has a parent`() {
    val builder = createEmptyBuilder()
    builder addEntity ParentAbEntity(MySource) {
      children = listOf(ChildFirstEntity("common", "first", MySource), ChildFirstEntity("common", "second", MySource))
    }
    val parent = builder.entities(ParentAbEntity::class.java).single()
    val children = builder.entities(ChildFirstEntity::class.java).toList()

    removeParentReference(builder, ONE_TO_ABSTRACT_MANY_CONNECTION_ID, parent, children.last())

    assertFailsWith<AssertionError> {
      (builder.toSnapshot() as AbstractEntityStorage).assertConsistency()
    }
  }

  @Test
  fun `abstract many orphan of another concrete type fails consistency check`() {
    val builder = createEmptyBuilder()
    builder addEntity ParentAbEntity(MySource) {
      children = listOf(ChildFirstEntity("common", "first", MySource), ChildSecondEntity("common", "second", MySource))
    }
    val parent = builder.entities(ParentAbEntity::class.java).single()
    val child = builder.entities(ChildSecondEntity::class.java).single()

    removeParentReference(builder, ONE_TO_ABSTRACT_MANY_CONNECTION_ID, parent, child)

    assertFailsWith<AssertionError> {
      (builder.toSnapshot() as AbstractEntityStorage).assertConsistency()
    }
  }

  @Test
  fun `abstract many only orphan fails consistency check`() {
    val builder = createEmptyBuilder()
    builder addEntity ParentAbEntity(MySource) {
      children = listOf(ChildFirstEntity("common", "first", MySource))
    }
    val parent = builder.entities(ParentAbEntity::class.java).single()
    val child = builder.entities(ChildFirstEntity::class.java).single()

    removeParentReference(builder, ONE_TO_ABSTRACT_MANY_CONNECTION_ID, parent, child)

    assertFailsWith<AssertionError> {
      (builder.toSnapshot() as AbstractEntityStorage).assertConsistency()
    }
  }

  @Test
  fun `abstract one to one orphan fails consistency check`() {
    val builder = createEmptyBuilder()
    builder addEntity ParentSingleAbEntity(MySource) {
      this.child = ChildSingleFirstEntity("common", "first", MySource)
    }
    val parent = builder.entities(ParentSingleAbEntity::class.java).single()
    val child = builder.entities(ChildSingleFirstEntity::class.java).single()

    removeParentReference(builder, ABSTRACT_ONE_TO_ONE_CONNECTION_ID, parent, child)

    assertFailsWith<AssertionError> {
      (builder.toSnapshot() as AbstractEntityStorage).assertConsistency()
    }
  }

  private fun removeParentReference(builder: MutableEntityStorage,
                                    connectionId: ConnectionId,
                                    parent: WorkspaceEntity,
                                    child: WorkspaceEntity) {
    val mutableStorage = builder as MutableEntityStorageImpl
    mutableStorage.refs.removeParentToChildRef(connectionId,
                                               (parent as WorkspaceEntityBase).id.asParent(),
                                               (child as WorkspaceEntityBase).id.asChild())
  }

  private companion object {
    val ONE_TO_ONE_CONNECTION_ID: ConnectionId = ConnectionId.create(OoParentEntity::class.java,
                                                                      OoChildEntity::class.java,
                                                                      ConnectionId.ConnectionType.ONE_TO_ONE,
                                                                      false)
    val ONE_TO_MANY_CONNECTION_ID: ConnectionId = ConnectionId.create(ParentMultipleEntity::class.java,
                                                                       ChildMultipleEntity::class.java,
                                                                       ConnectionId.ConnectionType.ONE_TO_MANY,
                                                                       false)
    val ONE_TO_ABSTRACT_MANY_CONNECTION_ID: ConnectionId = ConnectionId.create(ParentAbEntity::class.java,
                                                                                ChildAbstractBaseEntity::class.java,
                                                                                ConnectionId.ConnectionType.ONE_TO_ABSTRACT_MANY,
                                                                                false)
    val ABSTRACT_ONE_TO_ONE_CONNECTION_ID: ConnectionId = ConnectionId.create(ParentSingleAbEntity::class.java,
                                                                               ChildSingleAbstractBaseEntity::class.java,
                                                                               ConnectionId.ConnectionType.ABSTRACT_ONE_TO_ONE,
                                                                               false)
  }
}
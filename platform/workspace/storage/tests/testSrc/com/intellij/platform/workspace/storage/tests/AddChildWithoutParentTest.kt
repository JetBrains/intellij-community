// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.tests

import com.intellij.platform.workspace.storage.ConnectionId
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.instrumentation.instrumentation
import com.intellij.platform.workspace.storage.testEntities.entities.ChildAbstractBaseEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ChildEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ChildFirstEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ChildMultipleEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ChildSingleAbstractBaseEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ChildSingleFirstEntity
import com.intellij.platform.workspace.storage.testEntities.entities.MySource
import com.intellij.platform.workspace.storage.testEntities.entities.ParentAbEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ParentEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ParentMultipleEntity
import com.intellij.platform.workspace.storage.testEntities.entities.ParentSingleAbEntity
import com.intellij.testFramework.assertErrorLogged
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class AddChildWithoutParentTest {
  @Test
  fun `one to one connection rejects null parent for non-nullable reference`() {
    val builder = MutableEntityStorage.create()
    val child = ChildEntity("child", MySource)
    val parent = ParentEntity("parent", MySource) {
      this.child = child
    }
    builder.addEntity(parent)

    assertErrorLogged<Throwable> {
      builder.instrumentation.addChild(ONE_TO_ONE_CONNECTION_ID, null, child)
    }

    assertEquals("parent", builder.entities(ChildEntity::class.java).single().parentEntity.parentData)
  }

  @Test
  fun `one to many connection rejects null parent for non-nullable reference`() {
    val builder = MutableEntityStorage.create()
    val child = ChildMultipleEntity("child", MySource)
    val parent = ParentMultipleEntity("parent", MySource) {
      children = listOf(child)
    }
    builder.addEntity(parent)

    assertErrorLogged<Throwable> {
      builder.instrumentation.addChild(ONE_TO_MANY_CONNECTION_ID, null, child)
    }

    assertEquals("parent", builder.entities(ChildMultipleEntity::class.java).single().parentEntity.parentData)
  }

  @Test
  fun `one to abstract many connection rejects null parent for non-nullable reference`() {
    val builder = MutableEntityStorage.create()
    val child = ChildFirstEntity("common", "first", MySource)
    val parent = ParentAbEntity(MySource) {
      children = listOf(child)
    }
    builder.addEntity(parent)

    assertErrorLogged<Throwable> {
      builder.instrumentation.addChild(ONE_TO_ABSTRACT_MANY_CONNECTION_ID, null, child)
    }

    assertEquals(listOf(builder.entities(ChildFirstEntity::class.java).single()),
                 builder.entities(ParentAbEntity::class.java).single().children)
  }

  @Test
  fun `abstract one to one connection rejects null parent for non-nullable reference`() {
    val builder = MutableEntityStorage.create()
    val child = ChildSingleFirstEntity("common", "first", MySource)
    val parent = ParentSingleAbEntity(MySource) {
      this.child = child
    }
    builder.addEntity(parent)

    assertErrorLogged<Throwable> {
      builder.instrumentation.addChild(ABSTRACT_ONE_TO_ONE_CONNECTION_ID, null, child)
    }

    assertEquals(builder.entities(ChildSingleFirstEntity::class.java).single(),
                 builder.entities(ParentSingleAbEntity::class.java).single().child)
  }

  private companion object {
    val ONE_TO_ONE_CONNECTION_ID: ConnectionId = ConnectionId.create(ParentEntity::class.java, ChildEntity::class.java,
                                                                      ConnectionId.ConnectionType.ONE_TO_ONE, false)
    val ONE_TO_MANY_CONNECTION_ID: ConnectionId = ConnectionId.create(ParentMultipleEntity::class.java,
                                                                       ChildMultipleEntity::class.java,
                                                                       ConnectionId.ConnectionType.ONE_TO_MANY, false)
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
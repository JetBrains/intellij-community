// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.tests

import com.intellij.platform.workspace.storage.impl.MutableEntityStorageImpl
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.assertConsistency
import com.intellij.platform.workspace.storage.impl.exceptions.SymbolicIdAlreadyExistsException
import com.intellij.platform.workspace.storage.testEntities.entities.LinkedListEntity
import com.intellij.platform.workspace.storage.testEntities.entities.LinkedListEntityId
import com.intellij.platform.workspace.storage.testEntities.entities.MySource
import com.intellij.platform.workspace.storage.testEntities.entities.NameId
import com.intellij.platform.workspace.storage.testEntities.entities.NamedEntity
import com.intellij.platform.workspace.storage.testEntities.entities.XChildEntity
import com.intellij.platform.workspace.storage.testEntities.entities.XParentEntity
import com.intellij.platform.workspace.storage.testEntities.entities.modifyLinkedListEntity
import com.intellij.platform.workspace.storage.testEntities.entities.modifyNamedEntity
import com.intellij.platform.workspace.storage.testEntities.entities.modifyXParentEntity
import com.intellij.testFramework.assertErrorLogged
import org.assertj.core.api.Assertions.assertThat
import com.intellij.testFramework.assertNoErrorLogged
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNotNull
import kotlin.test.assertEquals

class EntityWithSymbolicIdInPStorageTest {

  private lateinit var builder: MutableEntityStorageImpl

  @BeforeEach
  fun setUp() {
    builder = createEmptyBuilder()
  }

  @Test
  fun `add remove entity`() {
    val foo = builder addEntity LinkedListEntity("foo", LinkedListEntityId("bar"), MySource)
    builder.assertConsistency()
    Assertions.assertNull(foo.next.resolve(builder))
    Assertions.assertNull(foo.next.resolve(builder.toSnapshot()))
    val bar = builder addEntity LinkedListEntity("bar", LinkedListEntityId("baz"), MySource)
    builder.assertConsistency()
    assertEquals(bar, foo.next.resolve(builder))
    assertEquals(bar, foo.next.resolve(builder.toSnapshot()))
    builder.removeEntity(bar)
    builder.assertConsistency()
    Assertions.assertNull(foo.next.resolve(builder))
  }

  @Test
  fun `change target entity name`() {
    builder addEntity LinkedListEntity("foo", LinkedListEntityId("bar"), MySource)
    val foo = builder.entities(LinkedListEntity::class.java).single { it.myName == "foo" }
    val bar = builder addEntity LinkedListEntity("bar", LinkedListEntityId("baz"), MySource)
    builder.assertConsistency()
    assertEquals(bar, foo.next.resolve(builder))
    builder.modifyLinkedListEntity(bar) {
      myName = "baz"
    }
    builder.assertConsistency()
    assertEquals("baz", bar.myName)
    assertEquals(bar, foo.next.resolve(builder))
  }

  @Test
  fun `change name in reference`() {
    val foo = builder addEntity LinkedListEntity("foo", LinkedListEntityId("bar"), MySource)
    val bar = builder addEntity LinkedListEntity("bar", LinkedListEntityId("baz"), MySource)
    val baz = builder addEntity LinkedListEntity("baz", LinkedListEntityId("foo"), MySource)
    builder.assertConsistency()
    assertEquals(bar, foo.next.resolve(builder))
    val newFoo = builder.modifyLinkedListEntity(foo) {
      next = LinkedListEntityId("baz")
    }
    builder.assertConsistency()
    assertEquals(baz, newFoo.next.resolve(builder))
  }

  @Test
  fun `remove child entity with parent entity`() {
    val parent = builder addEntity XParentEntity("parent", MySource)
    builder addEntity XChildEntity("child", MySource) child@{
      builder.modifyXParentEntity(parent) parent@{
        this@child.parentEntity = this@parent
      }
    }
    builder.assertConsistency()
    builder.removeEntity(parent)
    builder.assertConsistency()
    assertThat(builder.entities(XChildEntity::class.java).toList()).isEmpty()
  }

  @Test
  fun `add entity with existing persistent id`() {
    builder = createEmptyBuilder()
    assertErrorLogged<SymbolicIdAlreadyExistsException> {
      builder addEntity NamedEntity("MyName", MySource) {
        this.additionalProperty = null
        children = emptyList()
      }
      builder addEntity NamedEntity("MyName", MySource) {
        this.additionalProperty = null
        children = emptyList()
      }
    }
  }

  @Test
  @Disabled("Incorrect test")
  fun `add entity with existing persistent id - restoring after exception`() {
    builder = createEmptyBuilder()
    try {
      builder addEntity NamedEntity("MyName", MySource) {
        this.additionalProperty = null
        children = emptyList()
      }
      builder addEntity NamedEntity("MyName", MySource) {
        this.additionalProperty = null
        children = emptyList()
      }
    }
    catch (e: AssertionError) {
      assert(e.cause is SymbolicIdAlreadyExistsException)
      assertThat(builder.entities(NamedEntity::class.java).toList()).singleElement()
    }
  }

  @Test
  fun `modify entity to repeat persistent id`() {
    builder = createEmptyBuilder()
    assertErrorLogged<SymbolicIdAlreadyExistsException> {
      builder addEntity NamedEntity("MyName", MySource) {
        this.additionalProperty = null
        children = emptyList()
      }
      val namedEntity = builder addEntity NamedEntity("AnotherId", MySource) {
        this.additionalProperty = null
        children = emptyList()
      }
      builder.modifyNamedEntity(namedEntity) {
        this.myName = "MyName"
      }
    }
  }

  @Test
  fun `modify entity to repeat persistent id - restoring after exception`() {
    val theName = "MyName"
    builder = createEmptyBuilder()
    assertErrorLogged<SymbolicIdAlreadyExistsException> {
      builder addEntity NamedEntity(theName, MySource) {
        this.additionalProperty = null
        children = emptyList()
      }
      val namedEntity = builder addEntity NamedEntity("Another$theName", MySource)
      builder.modifyNamedEntity(namedEntity) {
        this.myName = theName
      }
    }
    assertSingleNameEntity(theName)
  }

  private fun assertSingleNameEntity(name: String): NamedEntity {
    val entities = builder.entities(NamedEntity::class.java).toList()
    assertEquals(1, entities.size)
    assertEquals(name, entities.single().myName)
    return entities.single()
  }

  @Test
  fun `modify entity does not fail when symbolicIdIndex already points to the same entity`() {
    val entityOldName = "old name"
    val entityNewName = "new name"
    val entityNewId = NameId(entityNewName)

    val entity = builder addEntity NamedEntity(entityOldName, MySource)
    val entityId = (entity as WorkspaceEntityBase).id
    builder.indexes.symbolicIdIndex.index(entityId, entityNewId)

    val modified: NamedEntity = run {
      var tmp: NamedEntity? = null
      assertNoErrorLogged {
        tmp = builder.modifyNamedEntity(entity) {
          this.myName = entityNewName
        }
      }
      assertNotNull(tmp)
      tmp
    }

    assertEquals(entityNewName, modified.myName)
    assertEquals(modified, entityNewId.resolve(builder))
    assertSingleNameEntity(entityNewName)
    builder.assertConsistency()
  }
}
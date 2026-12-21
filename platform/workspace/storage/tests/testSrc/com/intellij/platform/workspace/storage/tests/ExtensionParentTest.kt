// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.tests

import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.impl.MutableEntityStorageImpl
import com.intellij.platform.workspace.storage.testEntities.entities.AttachedEntityToNullableParent
import com.intellij.platform.workspace.storage.testEntities.entities.MainEntityToParent
import com.intellij.platform.workspace.storage.testEntities.entities.MySource
import com.intellij.platform.workspace.storage.testEntities.entities.modifyAttachedEntityToNullableParent
import com.intellij.platform.workspace.storage.testEntities.entities.modifyMainEntityToParent
import com.intellij.platform.workspace.storage.testEntities.entities.nullableParentRef
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ExtensionParentTest {
  private val childData = "xyz"
  private val parentData = "123"
  private lateinit var builder: MutableEntityStorageImpl

  @BeforeEach
  fun setUp() {
    builder = createEmptyBuilder()
  }
  
  private inline fun <reified E : WorkspaceEntity> EntityStorage.assertSingleEntity(): E {
    val list = entities(E::class.java).toList()
    assertEquals(1, list.size)
    return list.single()
  }

  private fun checkParentAndChild() {
    val child = builder.assertSingleEntity<AttachedEntityToNullableParent>()
    val parentFromChild = child.nullableParentRef
    assertNotNull(parentFromChild)
    assertEquals(parentData, parentFromChild.x)

    val parent = builder.assertSingleEntity<MainEntityToParent>()
    val childFromParent = parent.childRef
    assertNotNull(childFromParent)
    assertEquals(childData, childFromParent.data)
  }

  @Test
  fun `access by extension`() {
    builder.addEntity(AttachedEntityToNullableParent(childData, MySource) {
      nullableParentRef = MainEntityToParent(parentData, MySource)
    })

    checkParentAndChild()
  }

  @Test
  fun `access by extension reversed`() {
    builder.addEntity(MainEntityToParent("123", MySource) {
      childRef = AttachedEntityToNullableParent("xyz", MySource)
    })

    checkParentAndChild()
  }

  @Test
  fun `access by extension without builder`() {
    val child = AttachedEntityToNullableParent(childData, MySource) {
      nullableParentRef = MainEntityToParent(parentData, MySource)
    }

    assertEquals(childData, child.data)
    val parentFromChild = child.nullableParentRef
    assertNotNull(parentFromChild)
    assertEquals(parentData, parentFromChild.x)
    val childFromParent = parentFromChild.childRef
    assertNotNull(childFromParent)
    assertEquals(childData, childFromParent.data)
  }

  @Test
  fun `access by extension without builder reversed`() {
    val parent = MainEntityToParent(parentData, MySource) {
      childRef = AttachedEntityToNullableParent(childData, MySource)
    }

    assertEquals(parentData, parent.x)
    val childFromParent = parent.childRef
    assertNotNull(childFromParent)
    assertEquals(childData, childFromParent.data)
    val parentFromChild = childFromParent.nullableParentRef
    assertNotNull(parentFromChild)
    assertEquals(parentData, parentFromChild.x)
  }

  @Test
  fun `access by extension, create then add`() {
    val entity = AttachedEntityToNullableParent(childData, MySource) {
      nullableParentRef = MainEntityToParent(parentData, MySource)
    }
    builder.addEntity(entity)
    checkParentAndChild()
  }

  @Test
  fun `access by extension, create then add reversed`() {
    val entity = MainEntityToParent(parentData, MySource) {
      childRef = AttachedEntityToNullableParent(childData, MySource)
    }
    builder.addEntity(entity)
    checkParentAndChild()
  }

  @Test
  fun `access by extension in modify`() {
    builder addEntity AttachedEntityToNullableParent(childData, MySource) {
      nullableParentRef = MainEntityToParent(parentData, MySource)
    }
    val anotherParentData = "$parentData-another"
    val anotherParent = MainEntityToParent(anotherParentData, MySource)
    
    run {
      val child = builder.assertSingleEntity<AttachedEntityToNullableParent>()
      builder.modifyAttachedEntityToNullableParent(child) {
        val currentParent = nullableParentRef
        assertNotNull(currentParent)
        assertEquals(parentData, currentParent.x)
        nullableParentRef = anotherParent
      }
    }

    val child = builder.assertSingleEntity<AttachedEntityToNullableParent>()
    val parentFromChild = child.nullableParentRef
    assertNotNull(parentFromChild)
    assertEquals(anotherParentData, parentFromChild.x)
  }

  @Test
  fun `access by extension in modify reversed`() {
    builder addEntity AttachedEntityToNullableParent(childData, MySource) {
      nullableParentRef = MainEntityToParent(parentData, MySource)
    }
    val anotherChildData = "$childData-another"
    val anotherChild = AttachedEntityToNullableParent(anotherChildData, MySource)

    run {
      val parent = builder.assertSingleEntity<MainEntityToParent>()
      builder.modifyMainEntityToParent(parent) {
        val currentChild = childRef
        assertNotNull(currentChild)
        assertEquals(childData, currentChild.data)
        childRef = anotherChild
      }
    }

    val parent = builder.assertSingleEntity<MainEntityToParent>()
    val childFromParent = parent.childRef
    assertNotNull(childFromParent)
    assertEquals(anotherChildData, childFromParent.data)
  }

  @Test
  fun `assigning null to extension removes correctly`() {
    val entity = MainEntityToParent(parentData, MySource) {
      childRef = AttachedEntityToNullableParent(childData, MySource)
    }
    builder.addEntity(entity)

    run {
      val parent = builder.assertSingleEntity<MainEntityToParent>()
      assertNotNull(parent.childRef)

      val child = builder.assertSingleEntity<AttachedEntityToNullableParent>()
      assertNotNull(child.nullableParentRef)

      builder.modifyAttachedEntityToNullableParent(child) {
        nullableParentRef = null
      }
    }

    val parent = builder.assertSingleEntity<MainEntityToParent>()
    assertNull(parent.childRef)
    val child = builder.assertSingleEntity<AttachedEntityToNullableParent>()
    assertNull(child.nullableParentRef)
  }

  @Test
  fun `assigning null to extension removes correctly reversed`() {
    val entity = MainEntityToParent(parentData, MySource) {
      childRef = AttachedEntityToNullableParent(childData, MySource)
    }
    builder.addEntity(entity)

    run {
      val parent = builder.assertSingleEntity<MainEntityToParent>()
      assertNotNull(parent.childRef)

      val child = builder.assertSingleEntity<AttachedEntityToNullableParent>()
      assertNotNull(child.nullableParentRef)

      builder.modifyMainEntityToParent(parent) {
        childRef = null
      }
    }

    val parent = builder.assertSingleEntity<MainEntityToParent>()
    assertNull(parent.childRef)
    val child = builder.assertSingleEntity<AttachedEntityToNullableParent>()
    assertNull(child.nullableParentRef)
  }
}

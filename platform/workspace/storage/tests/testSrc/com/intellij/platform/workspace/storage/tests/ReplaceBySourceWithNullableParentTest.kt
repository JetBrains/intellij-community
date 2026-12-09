// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.tests

import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.testEntities.entities.AnotherSource
import com.intellij.platform.workspace.storage.testEntities.entities.ExtensionChildWithSymbolicId
import com.intellij.platform.workspace.storage.testEntities.entities.MySource
import com.intellij.platform.workspace.storage.testEntities.entities.ParentWithSymbolicId
import com.intellij.platform.workspace.storage.testEntities.entities.parent
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class ReplaceBySourceWithNullableParentTest {
  private val parentProperties = "parentKey" to "parentData"
  private val childProperties = "childKey" to "childData"
  private fun change(value: String) = "Irrelevant $value"
  
  @Test
  fun `add child`() {
    [val parentKeyValue, val parentData] = parentProperties
    [val childKeyValue, val childData] = childProperties
    
    val builder1 = createEmptyBuilder()
    builder1 addEntity ParentWithSymbolicId(parentKeyValue, parentData, AnotherSource)
    
    val builder2 = createEmptyBuilder()
    builder2 addEntity ParentWithSymbolicId(parentKeyValue, change(parentData), AnotherSource) {
      child = ExtensionChildWithSymbolicId(childKeyValue, childData, MySource)
    }
    
    val parentInB2 = builder2.entities<ParentWithSymbolicId>().single()
    val childInB2 = builder2.entities<ExtensionChildWithSymbolicId>().single()
    assertEquals(parentInB2.child, childInB2)
    assertEquals(childInB2.parent, parentInB2)
    assertTrue(builder1.entities<ExtensionChildWithSymbolicId>().none())
    
    builder1.replaceBySource({ it is MySource }, builder2)

    val parentInB1 = builder1.entities<ParentWithSymbolicId>().single()
    val childInB1 = builder1.entities<ExtensionChildWithSymbolicId>().single()
    assertEquals(parentData, parentInB1.data)
    assertEquals(parentInB1, childInB1.parent)
    assertEquals(childInB1, parentInB1.child)
  }

  @Test
  fun `add parent, child does not match filter`() {
    [val parentKeyValue, val parentData] = parentProperties
    [val childKeyValue, val childData] = childProperties

    val builder1 = createEmptyBuilder()
    builder1 addEntity ExtensionChildWithSymbolicId(childKeyValue, childData, AnotherSource)

    val builder2 = createEmptyBuilder()
    builder2 addEntity ParentWithSymbolicId(parentKeyValue, parentData, MySource) {
      child = ExtensionChildWithSymbolicId(childKeyValue, change(childData), AnotherSource)
    }

    val parentInB2 = builder2.entities<ParentWithSymbolicId>().single()
    val childInB2 = builder2.entities<ExtensionChildWithSymbolicId>().single()
    assertEquals(parentInB2.child, childInB2)
    assertEquals(childInB2.parent, parentInB2)
    assertTrue(builder1.entities<ParentWithSymbolicId>().none())

    builder1.replaceBySource({ it is MySource }, builder2)

    val parentInB1 = builder1.entities<ParentWithSymbolicId>().single()
    val childInB1 = builder1.entities<ExtensionChildWithSymbolicId>().single()
    assertEquals(parentData, parentInB1.data)
    assertEquals(childData, childInB1.data)
    assertEquals(parentInB1, childInB1.parent)
    assertEquals(childInB1, parentInB1.child)
  }

  @Test
  fun `add parent, child matches filter`() {
    [val parentKeyValue, val parentData] = parentProperties
    [val childKeyValue, val childData] = childProperties

    val builder1 = createEmptyBuilder()
    builder1 addEntity ExtensionChildWithSymbolicId(childKeyValue, change(childData), MySource)

    val builder2 = createEmptyBuilder()
    builder2 addEntity ParentWithSymbolicId(parentKeyValue, parentData, MySource) {
      child = ExtensionChildWithSymbolicId(childKeyValue, childData, MySource)
    }

    val parentInB2 = builder2.entities<ParentWithSymbolicId>().single()
    val childInB2 = builder2.entities<ExtensionChildWithSymbolicId>().single()
    assertEquals(parentInB2.child, childInB2)
    assertEquals(childInB2.parent, parentInB2)
    assertTrue(builder1.entities<ParentWithSymbolicId>().none())

    builder1.replaceBySource({ it is MySource }, builder2)

    val parentInB1 = builder1.entities<ParentWithSymbolicId>().single()
    val childInB1 = builder1.entities<ExtensionChildWithSymbolicId>().single()
    assertEquals(parentData, parentInB1.data)
    assertEquals(childData, childInB1.data)
    assertEquals(MySource, childInB1.entitySource)
    assertEquals(parentInB1, childInB1.parent)
    assertEquals(childInB1, parentInB1.child)
  }

  @Test
  fun `relabel child, child matches filter`() {
    [val parentKeyValue, val parentData] = parentProperties
    [val childKeyValue, val childData] = childProperties

    val builder1 = createEmptyBuilder()
    builder1 addEntity ParentWithSymbolicId(parentKeyValue, parentData, AnotherSource) {
      child = ExtensionChildWithSymbolicId(childKeyValue, change(childData), MySource)
    }

    val builder2 = createEmptyBuilder()
    builder2 addEntity ExtensionChildWithSymbolicId(childKeyValue, childData, MySource)

    val childInB2 = builder2.entities<ExtensionChildWithSymbolicId>().single()
    assertTrue(builder2.entities<ParentWithSymbolicId>().none())
    assertEquals(null, childInB2.parent)

    builder1.replaceBySource({ it is MySource }, builder2)

    val parentInB1 = builder1.entities<ParentWithSymbolicId>().single()
    val childInB1 = builder1.entities<ExtensionChildWithSymbolicId>().single()
    assertEquals(parentData, parentInB1.data)
    assertEquals(childData, childInB1.data)
    assertEquals(MySource, childInB1.entitySource)
    assertEquals(parentInB1, childInB1.parent)
    assertEquals(childInB1, parentInB1.child)
  }

  @Test
  fun `relabel child, child does not match filter`() {
    [val parentKeyValue, val parentData] = parentProperties
    [val childKeyValue, val childData] = childProperties

    val builder1 = createEmptyBuilder()
    builder1 addEntity ParentWithSymbolicId(parentKeyValue, parentData, AnotherSource) {
      child = ExtensionChildWithSymbolicId(childKeyValue, change(childData), AnotherSource)
    }

    val builder2 = createEmptyBuilder()
    builder2 addEntity ExtensionChildWithSymbolicId(childKeyValue, childData, MySource)

    val childInB2 = builder2.entities<ExtensionChildWithSymbolicId>().single()
    assertTrue(builder2.entities<ParentWithSymbolicId>().none())
    assertEquals(null, childInB2.parent)

    builder1.replaceBySource({ it is MySource }, builder2)

    val parentInB1 = builder1.entities<ParentWithSymbolicId>().single()
    val childInB1 = builder1.entities<ExtensionChildWithSymbolicId>().single()
    assertEquals(parentData, parentInB1.data)
    assertEquals(childData, childInB1.data)
    assertEquals(MySource, childInB1.entitySource)
    assertEquals(parentInB1, childInB1.parent)
    assertEquals(childInB1, parentInB1.child)
  }
}
// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.tests

import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityInternalApi
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.impl.ModifiableWorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.MutableEntityStorageImpl
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.assertConsistency
import com.intellij.platform.workspace.storage.impl.exceptions.SymbolicIdAlreadyExistsException
import com.intellij.platform.workspace.storage.testEntities.entities.AnotherSource
import com.intellij.platform.workspace.storage.testEntities.entities.MySource
import com.intellij.platform.workspace.storage.testEntities.entities.PCDId1
import com.intellij.platform.workspace.storage.testEntities.entities.PCDIdChild
import com.intellij.platform.workspace.storage.testEntities.entities.PCDIdExtension
import com.intellij.platform.workspace.storage.testEntities.entities.PcdChildEntity
import com.intellij.platform.workspace.storage.testEntities.entities.PcdChildEntityBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.PcdChildReferencer
import com.intellij.platform.workspace.storage.testEntities.entities.PcdExtensionChild
import com.intellij.platform.workspace.storage.testEntities.entities.PcdParent1Entity
import com.intellij.platform.workspace.storage.testEntities.entities.PcdParent2Entity
import com.intellij.platform.workspace.storage.testEntities.entities.TripleBotManyEntity
import com.intellij.platform.workspace.storage.testEntities.entities.TripleBotManyId
import com.intellij.platform.workspace.storage.testEntities.entities.TripleBotSingleEntity
import com.intellij.platform.workspace.storage.testEntities.entities.TripleBotSingleId
import com.intellij.platform.workspace.storage.testEntities.entities.TripleMidEntity
import com.intellij.platform.workspace.storage.testEntities.entities.TripleMidEntityBuilder
import com.intellij.platform.workspace.storage.testEntities.entities.TripleMidId
import com.intellij.platform.workspace.storage.testEntities.entities.TripleTopEntity
import com.intellij.platform.workspace.storage.testEntities.entities.TripleTopId
import com.intellij.platform.workspace.storage.testEntities.entities.extensionChildren
import com.intellij.platform.workspace.storage.testEntities.entities.modifyPcdExtensionChild
import com.intellij.platform.workspace.storage.testEntities.entities.modifyPcdParent1Entity
import com.intellij.platform.workspace.storage.testEntities.entities.modifyPcdParent2Entity
import com.intellij.platform.workspace.storage.testEntities.entities.modifyTripleMidEntity
import com.intellij.platform.workspace.storage.testEntities.entities.modifyTripleTopEntity
import com.intellij.platform.workspace.storage.toBuilder
import com.intellij.testFramework.assertErrorLogged
import com.intellij.testFramework.assertNoErrorLogged
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNotNull
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** see also [ReplaceBySourceTest.`replaceBySource after reparenting entity with dependent symbolicId`] */
class EntityWithDependentSymbolicIdsTest {

  private lateinit var builder: MutableEntityStorageImpl

  @BeforeEach
  fun setUp() {
    builder = createEmptyBuilder()
  }

  private fun addParent1AndParent2(): Pair<PcdParent1Entity, PcdParent2Entity> {
    val parent1 = builder addEntity PcdParent1Entity("parentName1", 1, MySource)
    val parent2 = builder addEntity PcdParent2Entity("parentName2", 2, MySource)
    return parent1 to parent2
  }

  private data class TripleEntityChain(
    val top: TripleTopEntity,
    val mid: TripleMidEntity,
    val botMany: TripleBotManyEntity,
    val botSingle: TripleBotSingleEntity,
  )

  private fun addTripleChain(
    storage: MutableEntityStorage,
    topName: String = "top",
    midName: String = "mid",
    botManyName: String = "bot-many",
    botSingleName: String = "bot-single",
    entitySource: EntitySource = MySource,
  ): TripleEntityChain {
    val top = storage addEntity TripleTopEntity(topName, entitySource)
    val mid = storage addEntity TripleMidEntity(midName, entitySource) addMid@{
      storage.modifyTripleTopEntity(top) top@{
        this@addMid.parent = this@top
      }
    }
    val botMany = addTripleBotMany(storage, mid, botManyName, entitySource)
    val botSingle = storage addEntity TripleBotSingleEntity(botSingleName, entitySource) addBot@{
      storage.modifyTripleMidEntity(mid) mid@{
        this@addBot.parent = this@mid
      }
    }
    return TripleEntityChain(top, mid, botMany, botSingle)
  }

  private fun addTripleBotMany(
    storage: MutableEntityStorage,
    mid: TripleMidEntity,
    name: String,
    entitySource: EntitySource = MySource,
  ): TripleBotManyEntity = storage addEntity TripleBotManyEntity(name, entitySource) addBot@{
    storage.modifyTripleMidEntity(mid) mid@{
      this@addBot.parent = this@mid
    }
  }

  private fun reparentTripleMid(
    storage: MutableEntityStorage,
    mid: TripleMidEntity,
    top: TripleTopEntity,
  ): TripleMidEntity = storage.modifyTripleMidEntity(mid) modMid@{
    storage.modifyTripleTopEntity(top) modTop@{
      this@modMid.parent = this@modTop
    }
  }

  private fun assertTripleChainIds(
    storage: MutableEntityStorage,
    topId: TripleTopId,
    midId: TripleMidId,
    botManyId: TripleBotManyId,
    botSingleId: TripleBotSingleId,
  ) {
    val top = topId.resolve(storage)
    val mid = midId.resolve(storage)
    val botMany = botManyId.resolve(storage)
    val botSingle = botSingleId.resolve(storage)
    assertEquals(topId, top?.symbolicId)
    assertEquals(midId, mid?.symbolicId)
    assertEquals(botManyId, botMany?.symbolicId)
    assertEquals(botSingleId, botSingle?.symbolicId)
    assertEquals(topId, mid?.parent?.symbolicId)
    assertEquals(midId, botMany?.parent?.symbolicId)
    assertEquals(midId, botSingle?.parent?.symbolicId)
  }

  private fun attachChild(data: Boolean, parent1: PcdParent1Entity, parent2: PcdParent2Entity): PcdChildEntity {
    return builder addEntity PcdChildEntity(data, MySource) addChild@{
      builder.modifyPcdParent1Entity(parent1) par1@{
        this@addChild.parent1 = this@par1
      }
      builder.modifyPcdParent2Entity(parent2) par2@{
        this@addChild.parent2 = this@par2
      }
    }
  }

  @Test
  fun `add parents and child that uses their id`() {
    val (parent1, parent2) = addParent1AndParent2()

    val parent1Id = parent1.symbolicId
    val parent2Id = parent2.symbolicId
    val childId = PCDIdChild(false, parent1Id, parent2Id)

    builder.assertConsistency()
    val child = attachChild(false, parent1, parent2)
    builder.assertConsistency()
    assertEquals(parent1, parent1Id.resolve(builder))
    assertEquals(parent2, parent2Id.resolve(builder))
    assertEquals(child, childId.resolve(builder))
    builder.removeEntity(parent1)
    builder.assertConsistency()
    Assertions.assertNull(parent1Id.resolve(builder))
    assertEquals(parent2, parent2Id.resolve(builder))
    Assertions.assertNull(childId.resolve(builder))
  }

  @Test
  fun `add parent and child that uses its id with reversed setter`() {
    val (parent1, parent2) = addParent1AndParent2()

    val parent1Id = parent1.symbolicId
    val parent2Id = parent2.symbolicId
    val childId = PCDIdChild(false, parent1Id, parent2Id)

    builder.assertConsistency()
    val child = builder addEntity PcdChildEntity(false, MySource) addChild@{
      builder.modifyPcdParent1Entity(parent1) par1@{
        this@addChild.parent1 = this@par1
      }
      builder.modifyPcdParent2Entity(parent2) par2@{
        this@par2.children += this@addChild // reversed setter
      }
    }
    builder.assertConsistency()
    assertEquals(parent1, parent1Id.resolve(builder))
    assertEquals(parent2, parent2Id.resolve(builder))
    assertEquals(child, childId.resolve(builder))
    builder.removeEntity(parent1)
    builder.assertConsistency()
    Assertions.assertNull(parent1Id.resolve(builder))
    assertEquals(parent2, parent2Id.resolve(builder))
    Assertions.assertNull(childId.resolve(builder))
  }

  @Test
  fun `add child then change parent id`() {
    val (parent1, parent2) = addParent1AndParent2()

    val firstParent1Id = parent1.symbolicId
    val parent2Id = parent2.symbolicId
    val firstChildId = PCDIdChild(false, firstParent1Id, parent2Id)

    builder.assertConsistency()
    val child = attachChild(false, parent1, parent2)
    builder.assertConsistency()
    val newName = "changedName"
    val newParent1 = builder.modifyPcdParent1Entity(parent1) par1@{
      name = newName
    }
    val newChild = newParent1.child
    builder.assertConsistency()
    Assertions.assertNull(firstParent1Id.resolve(builder))
    Assertions.assertNull(firstChildId.resolve(builder))
    val newParent1Id = PCDId1(newName)
    val newChildId = PCDIdChild(false, newParent1Id, parent2Id)
    assertEquals(newParent1, newParent1Id.resolve(builder))
    assertNotNull(newChild)
    assertEquals(newChild, newChildId.resolve(builder))
  }

  @Test
  fun `add child, add its referencer, change parent id`() {
    val (parent1, parent2) = addParent1AndParent2()
    attachChild(false, parent1, parent2)

    val firstParent1Id = parent1.symbolicId
    val parent2Id = parent2.symbolicId
    val firstChildId = PCDIdChild(false, firstParent1Id, parent2Id)
    val referencer = builder addEntity PcdChildReferencer("referencer", firstChildId, MySource)
    val snapshot1 = builder.toSnapshot()
    snapshot1.assertConsistency()
    Assertions.assertNotNull(referencer.relatedChildEntity.resolve(snapshot1))
    val builder2 = snapshot1.toBuilder()
    val newName = "changedName"
    builder2.modifyPcdParent1Entity(parent1) par1@{
      name = newName
    }
    val snapshot2 = builder2.toSnapshot()
    snapshot2.assertConsistency()
    val newReferencer = run {
      val all = snapshot2.entities<PcdChildReferencer>().toList()
      assertEquals(1, all.size)
      all.single()
    }
    val newChildId = PCDIdChild(false, PCDId1(newName), parent2Id)
    assertEquals(newChildId, newReferencer.relatedChildEntity)
    Assertions.assertNotNull(newReferencer.relatedChildEntity.resolve(snapshot2))
  }

  @Test
  fun `move child to another one to one parent from parent`() {
    val (parent1, parent2) = addParent1AndParent2()
    val child = attachChild(false, parent1, parent2)
    val oldChildId = child.symbolicId
    val childBuilder = run {
      var result: PcdChildEntityBuilder? = null
      builder.modifyPcdParent1Entity(parent1) {
        result = this.child
      }
      checkNotNull(result)
    }
    val newParent = builder addEntity PcdParent1Entity("parentName3", 3, MySource)

    builder.modifyPcdParent1Entity(newParent) {
      this.child = childBuilder
    }

    builder.assertConsistency()
    val movedChild = builder.entities(PcdChildEntity::class.java).single()
    assertEquals(movedChild, movedChild.symbolicId.resolve(builder))
    Assertions.assertNull(oldChildId.resolve(builder))
  }

  @Test
  fun `move child to another one to many parent from parent`() {
    val (parent1, parent2) = addParent1AndParent2()
    val child = attachChild(false, parent1, parent2)
    val oldChildId = child.symbolicId
    val childBuilder = run {
      var result: PcdChildEntityBuilder? = null
      builder.modifyPcdParent2Entity(parent2) {
        result = this.children.single()
      }
      checkNotNull(result)
    }
    val newParent = builder addEntity PcdParent2Entity("parentName3", 3, MySource)

    builder.modifyPcdParent2Entity(newParent) {
      this.children = listOf(childBuilder)
    }

    builder.assertConsistency()
    val movedChild = builder.entities(PcdChildEntity::class.java).single()
    assertEquals(movedChild, movedChild.symbolicId.resolve(builder))
    Assertions.assertNull(oldChildId.resolve(builder))
  }

  @Test
  fun `extension children with dependent symbolic id`() {
    val initialName = "parent"
    val changedName = "Blaine the Mono"
    val oneF = 1f
    val twoF = 2f

    val parent1 = builder addEntity PcdParent1Entity(initialName, 1, MySource) {
      extensionChildren = listOf(PcdExtensionChild(oneF, MySource))
    }
    val child2 = builder addEntity PcdExtensionChild(twoF, MySource) ext@{
      builder.modifyPcdParent1Entity(parent1) par@{
        this@ext.parent = this@par
      }
    }
    val parentId1 = PCDId1(initialName)
    val firstChildId1 = PCDIdExtension(oneF, parentId1)
    val secondChildId1 = PCDIdExtension(twoF, parentId1)
    val nonExistentChildId = PCDIdExtension(3f, parentId1)
    val snapshot1 = builder.toSnapshot()
    val parentInSnapshot = snapshot1.entities(PcdParent1Entity::class.java).single()
    assertEquals(2, parentInSnapshot.extensionChildren.size)
    assertEquals(parent1, parentId1.resolve(snapshot1))
    Assertions.assertNotNull(firstChildId1.resolve(snapshot1))
    assertEquals(child2, secondChildId1.resolve(snapshot1))
    Assertions.assertNull(nonExistentChildId.resolve(snapshot1))

    val newBuilder = snapshot1.toBuilder()
    val parent2 = newBuilder.modifyPcdParent1Entity(parentInSnapshot) {
      this.name = changedName
    }
    val snapshot2 = newBuilder.toSnapshot()

    val parentId2 = PCDId1(changedName)
    val firstChildId2 = PCDIdExtension(oneF, parentId2)
    val secondChildId2 = PCDIdExtension(twoF, parentId2)
    assertEquals(parent2, parentId2.resolve(snapshot2))
    Assertions.assertNull(parentId1.resolve(snapshot2))
    Assertions.assertNotNull(firstChildId2.resolve(snapshot2))
    Assertions.assertNull(firstChildId1.resolve(snapshot2))
    Assertions.assertNotNull(secondChildId2.resolve(snapshot2))
    Assertions.assertNull(secondChildId1.resolve(snapshot2))
    Assertions.assertNull(nonExistentChildId.resolve(snapshot2))
  }

  private fun addTwoParent1(): Pair<PcdParent1Entity, PcdParent1Entity> {
    val parent1 = builder addEntity PcdParent1Entity("parent1", 1, MySource)
    val parent2 = builder addEntity PcdParent1Entity("parent2", 2, MySource)
    return parent1 to parent2
  }

  @Test
  fun `reparent extension child via child modifier updates dependent symbolic id`() {
    val (parent1, parent2) = addTwoParent1()
    val oneF = 1f

    val child = builder addEntity PcdExtensionChild(oneF, MySource) addChild@{
      builder.modifyPcdParent1Entity(parent1) par@{
        this@addChild.parent = this@par
      }
    }
    // move child from parent1 to parent2 by modifying child property
    val movedChild = builder.modifyPcdExtensionChild(child) modChild@{
      builder.modifyPcdParent1Entity(parent2) par@{
        this@modChild.parent = this@par
      }
    }

    val oldChildId = PCDIdExtension(oneF, parent1.symbolicId)
    val newChildId = PCDIdExtension(oneF, parent2.symbolicId)
    assertEquals(newChildId, movedChild.symbolicId)
    Assertions.assertNull(oldChildId.resolve(builder))
    assertEquals(movedChild, newChildId.resolve(builder))

    val newChildOfParent1 = builder addEntity PcdExtensionChild(oneF, MySource) addChild@{
      builder.modifyPcdParent1Entity(parent1) par@{
        this@addChild.parent = this@par
      }
    }
    assertEquals(newChildOfParent1, oldChildId.resolve(builder))
    assertEquals(movedChild, newChildId.resolve(builder))
    builder.assertConsistency()
  }

  @Test
  fun `reparent extension child via parent modifier updates dependent symbolic id`() {
    val (parent1, parent2) = addTwoParent1()
    val oneF = 1f

    val child = builder addEntity PcdExtensionChild(oneF, MySource) addChild@{
      builder.modifyPcdParent1Entity(parent1) par@{
        this@addChild.parent = this@par
      }
    }
    // move child from parent1 to parent2 by modifying parent property
    builder.modifyPcdParent1Entity(parent2) par@{
      builder.modifyPcdExtensionChild(child) modChild@{
        this@par.extensionChildren += this@modChild
      }
    }

    val oldChildId = PCDIdExtension(oneF, parent1.symbolicId)
    val newChildId = PCDIdExtension(oneF, parent2.symbolicId)
    assertEquals(1, parent2.extensionChildren.size)
    val movedChild = parent2.extensionChildren.single()
    assertEquals(newChildId, movedChild.symbolicId)
    assertNull(oldChildId.resolve(builder))
    assertEquals(movedChild, newChildId.resolve(builder))

    val newChildOfParent1 = builder addEntity PcdExtensionChild(oneF, MySource) addChild@{
      builder.modifyPcdParent1Entity(parent1) par@{
        this@addChild.parent = this@par
      }
    }
    assertEquals(newChildOfParent1, oldChildId.resolve(builder))
    assertEquals(movedChild, newChildId.resolve(builder))
    builder.assertConsistency()
  }

  @Test
  fun `rename new parent after reparenting extension child updates dependent symbolic id`() {
    val (parent1, parent2) = addTwoParent1()
    val oneF = 1f

    val child = builder addEntity PcdExtensionChild(oneF, MySource) addChild@{
      builder.modifyPcdParent1Entity(parent1) par@{
        this@addChild.parent = this@par
      }
    } 
    // move child from parent1 to parent2 by modifying child property
    builder.modifyPcdExtensionChild(child) modChild@{
      builder.modifyPcdParent1Entity(parent2) par@{
        this@modChild.parent = this@par
      }
    }
    // rename parent2 => change its symbolicId
    val renamedParent2 = builder.modifyPcdParent1Entity(parent2) {
      name = "parent2Renamed"
    }

    val expectedChildId = PCDIdExtension(oneF, renamedParent2.symbolicId)
    assertEquals(1, renamedParent2.extensionChildren.size)
    val movedChild = renamedParent2.extensionChildren.single()
    
    assertEquals(expectedChildId, movedChild.symbolicId)
    assertEquals(movedChild, expectedChildId.resolve(builder))
    assertNull(PCDIdExtension(oneF, parent1.symbolicId).resolve(builder))
    builder.assertConsistency()
  }

  @Test
  @OptIn(WorkspaceEntityInternalApi::class)
  @Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
  fun `replaceBySource with stale dependent symbolic id does not log duplicate id`() {
    val parent1 = builder addEntity PcdParent1Entity("parent1", 1, AnotherSource)
    val parent2 = builder addEntity PcdParent1Entity("parent2", 2, AnotherSource)
    val data = 1f
    val child = builder addEntity PcdExtensionChild(data, AnotherSource) addChild@{
      builder.modifyPcdParent1Entity(parent1) parent@{
        this@addChild.parent = this@parent
      }
    }
    val newData = 2f
    builder addEntity PcdExtensionChild(newData, AnotherSource) addChild@{
      builder.modifyPcdParent1Entity(parent1) parent@{
        this@addChild.parent = this@parent
      }
    }
    val childEntityId = (child as WorkspaceEntityBase).id
    val newChildId = PCDIdExtension(newData, parent2.symbolicId)
    // Keep the destination ID mapped to this child while its parent link still points to parent1.
    builder.indexes.symbolicIdIndex.index(childEntityId, newChildId)

    assertEquals(PCDIdExtension(data, parent1.symbolicId), child.symbolicId)
    assertEquals(child, newChildId.resolve(builder))

    val replacement = createEmptyBuilder()
    replacement addEntity PcdParent1Entity("parent1", 1, MySource)
    val replacementParent2 = replacement addEntity PcdParent1Entity("parent2", 2, MySource)
    replacement addEntity PcdExtensionChild(newData, MySource) addChild@{
      replacement.modifyPcdParent1Entity(replacementParent2) parent@{
        this@addChild.parent = this@parent
      }
    }

    assertNoErrorLogged {
      builder.replaceBySource({ it == MySource }, replacement)
    }

    val movedChild = builder.entities<PcdExtensionChild>().single { it.parent.name == "parent2" }
    assertEquals(newChildId, movedChild.symbolicId)
  }

  @Test
  fun `reparent extension child via parent modifier without child modifyEntity updates dependent symbolic id`() {
    val (parent1, parent2) = addTwoParent1()
    val oneF = 1f

    builder addEntity PcdExtensionChild(oneF, MySource) addChild@{
      builder.modifyPcdParent1Entity(parent1) par@{
        this@addChild.parent = this@par
      }
    }

    builder.modifyPcdParent1Entity(parent2) par2@{
      builder.modifyPcdParent1Entity(parent1) par1@{
        val existingChild = this@par1.extensionChildren.single()
        this@par2.extensionChildren += existingChild
      }
    }

    val oldChildId = PCDIdExtension(oneF, parent1.symbolicId)
    val newChildId = PCDIdExtension(oneF, parent2.symbolicId)
    val movedChild = parent2.extensionChildren.single()
    assertEquals(newChildId, movedChild.symbolicId)
    assertNull(oldChildId.resolve(builder))
    assertEquals(movedChild, newChildId.resolve(builder))
    builder.assertConsistency()
  }

  @Test
  fun `reparent extension child and change key field in same modifyEntity avoids premature collision`() {
    val (parent1, parent2) = addTwoParent1()
    val oneF = 1f
    val twoF = 2f

    val child1 = builder addEntity PcdExtensionChild(oneF, MySource) addChild@{
      builder.modifyPcdParent1Entity(parent1) par@{
        this@addChild.parent = this@par
      }
    }
    val child2 = builder addEntity PcdExtensionChild(oneF, MySource) addChild@{
      builder.modifyPcdParent1Entity(parent2) par@{
        this@addChild.parent = this@par
      }
    }

    lateinit var movedChild: PcdExtensionChild
    assertNoErrorLogged {
      movedChild = builder.modifyPcdExtensionChild(child1) modChild@{
        builder.modifyPcdParent1Entity(parent2) par@{
          this@modChild.parent = this@par
        }
        this@modChild.data = twoF
      }
    }

    assertEquals(PCDIdExtension(twoF, parent2.symbolicId), movedChild.symbolicId)
    assertNull(PCDIdExtension(oneF, parent1.symbolicId).resolve(builder))
    assertEquals(child2, PCDIdExtension(oneF, parent2.symbolicId).resolve(builder))
    assertEquals(movedChild, PCDIdExtension(twoF, parent2.symbolicId).resolve(builder))
    assertEquals(2, parent2.extensionChildren.size)
    builder.assertConsistency()
  }

  @Test
  fun `relabel reparents extension child without scalar changes and updates dependent symbolic id`() {
    val (parent1, parent2) = addTwoParent1()
    val oneF = 1f

    val child = builder addEntity PcdExtensionChild(oneF, MySource) addChild@{
      builder.modifyPcdParent1Entity(parent1) par@{
        this@addChild.parent = this@par
      }
    }

    val updatedChild = builder.modifyEntity(WorkspaceEntity.Builder::class.java, child) {
      (this as ModifiableWorkspaceEntityBase<*, *>).relabel(child, setOf(parent2))
    } as PcdExtensionChild

    val oldChildId = PCDIdExtension(oneF, parent1.symbolicId)
    val newChildId = PCDIdExtension(oneF, parent2.symbolicId)
    assertEquals(newChildId, updatedChild.symbolicId)
    assertNull(oldChildId.resolve(builder))
    assertEquals(updatedChild, newChildId.resolve(builder))
    builder.assertConsistency()
  }

  @Test
  fun `applyChangesFrom after reparenting extension child preserves dependent symbolic id consistency`() {
    val (parent1, parent2) = addTwoParent1()
    val oneF = 1f

    val child = builder addEntity PcdExtensionChild(oneF, MySource) addChild@{
      builder.modifyPcdParent1Entity(parent1) par@{
        this@addChild.parent = this@par
      }
    }

    val snapshot = builder.toSnapshot()
    val diff = snapshot.toBuilder()
    val diffChild = diff.entities(PcdExtensionChild::class.java).single()
    val diffParent2 = parent2.symbolicId.resolve(diff)!!
    diff.modifyPcdExtensionChild(diffChild) modChild@{
      diff.modifyPcdParent1Entity(diffParent2) par@{
        this@modChild.parent = this@par
      }
    }

    val target = snapshot.toBuilder() as MutableEntityStorageImpl
    target.applyChangesFrom(diff)

    val oldChildId = PCDIdExtension(oneF, parent1.symbolicId)
    val newChildId = PCDIdExtension(oneF, parent2.symbolicId)
    assertNull(oldChildId.resolve(target))
    val appliedChild = newChildId.resolve(target)
    assertNotNull(appliedChild)
    assertEquals(newChildId, appliedChild.symbolicId)
    assertEquals(parent2.symbolicId, appliedChild.parent.symbolicId)
    target.assertConsistency()
  }

  @Test
  fun `reparent triple mid via child modifier updates dependent symbolic ids`() {
    val chain = addTripleChain(builder, topName = "top-1")
    val newTop = builder addEntity TripleTopEntity("top-2", MySource)
    val oldMidId = chain.mid.symbolicId
    val oldBotManyId = chain.botMany.symbolicId
    val oldBotSingleId = chain.botSingle.symbolicId

    val movedMid = reparentTripleMid(builder, chain.mid, newTop)

    val newTopId = newTop.symbolicId
    val newMidId = TripleMidId(chain.mid.name, newTopId)
    val newBotManyId = TripleBotManyId(chain.botMany.name, newMidId)
    val newBotSingleId = TripleBotSingleId(chain.botSingle.name, newMidId)
    assertEquals(newMidId, movedMid.symbolicId)
    assertNull(oldMidId.resolve(builder))
    assertNull(oldBotManyId.resolve(builder))
    assertNull(oldBotSingleId.resolve(builder))
    assertTripleChainIds(builder, newTopId, newMidId, newBotManyId, newBotSingleId)
    builder.assertConsistency()
  }

  @Test
  fun `reparent triple mid via parent modifier updates dependent symbolic ids`() {
    val chain = addTripleChain(builder, topName = "top-1")
    val newTop = builder addEntity TripleTopEntity("top-2", MySource)
    val oldMidId = chain.mid.symbolicId
    val oldBotManyId = chain.botMany.symbolicId
    val oldBotSingleId = chain.botSingle.symbolicId

    val midBuilder = run {
      var result: TripleMidEntityBuilder? = null
      builder.modifyTripleTopEntity(chain.top) {
        result = midChildren.single()
      }
      checkNotNull(result)
    }
    val movedTop = builder.modifyTripleTopEntity(newTop) { midChildren += midBuilder }

    val newTopId = movedTop.symbolicId
    val newMidId = TripleMidId(chain.mid.name, newTopId)
    val newBotManyId = TripleBotManyId(chain.botMany.name, newMidId)
    val newBotSingleId = TripleBotSingleId(chain.botSingle.name, newMidId)
    assertNull(oldMidId.resolve(builder))
    assertNull(oldBotManyId.resolve(builder))
    assertNull(oldBotSingleId.resolve(builder))
    assertTripleChainIds(builder, newTopId, newMidId, newBotManyId, newBotSingleId)
    builder.assertConsistency()
  }

  @Test
  fun `rename triple top updates dependent symbolic ids at both levels`() {
    val chain = addTripleChain(builder)
    val oldTopId = chain.top.symbolicId
    val oldMidId = chain.mid.symbolicId
    val oldBotManyId = chain.botMany.symbolicId
    val oldBotSingleId = chain.botSingle.symbolicId

    val renamedTop = builder.modifyTripleTopEntity(chain.top) { name = "top-renamed" }

    val newTopId = renamedTop.symbolicId
    val newMidId = TripleMidId(chain.mid.name, newTopId)
    val newBotManyId = TripleBotManyId(chain.botMany.name, newMidId)
    val newBotSingleId = TripleBotSingleId(chain.botSingle.name, newMidId)
    assertNull(oldTopId.resolve(builder))
    assertNull(oldMidId.resolve(builder))
    assertNull(oldBotManyId.resolve(builder))
    assertNull(oldBotSingleId.resolve(builder))
    assertTripleChainIds(builder, newTopId, newMidId, newBotManyId, newBotSingleId)
    builder.assertConsistency()
  }

  @Test
  fun `modifyEntity reparent and rename triple mid updates dependent symbolic ids`() {
    val chain = addTripleChain(builder, topName = "top-1")
    val newTop = builder addEntity TripleTopEntity("top-2", MySource)
    val oldMidId = chain.mid.symbolicId
    val oldBotManyId = chain.botMany.symbolicId
    val oldBotSingleId = chain.botSingle.symbolicId
    val newMidName = "mid-renamed"

    val movedMid = builder.modifyEntity(TripleMidEntityBuilder::class.java, chain.mid) modMid@{
      name = newMidName
      builder.modifyTripleTopEntity(newTop) modTop@{
        this@modMid.parent = this@modTop
      }
    }

    val newTopId = newTop.symbolicId
    val newMidId = TripleMidId(newMidName, newTopId)
    val newBotManyId = TripleBotManyId(chain.botMany.name, newMidId)
    val newBotSingleId = TripleBotSingleId(chain.botSingle.name, newMidId)
    assertEquals(newMidId, movedMid.symbolicId)
    assertNull(oldMidId.resolve(builder))
    assertNull(oldBotManyId.resolve(builder))
    assertNull(oldBotSingleId.resolve(builder))
    assertTripleChainIds(builder, newTopId, newMidId, newBotManyId, newBotSingleId)
    builder.assertConsistency()
  }

  @Test
  fun `replaceBySource adds triple chain without duplicate symbolic id errors`() {
    val replacement = createEmptyBuilder()
    val chain = addTripleChain(replacement, topName = "replacement-top")
    val topId = chain.top.symbolicId
    val midId = chain.mid.symbolicId
    val botManyId = chain.botMany.symbolicId
    val botSingleId = chain.botSingle.symbolicId

    assertNoErrorLogged {
      builder.replaceBySource({ it == MySource }, replacement)
    }

    assertTripleChainIds(builder, topId, midId, botManyId, botSingleId)
    builder.assertConsistency()
  }

  @Test
  fun `replaceBySource moves triple mid while its bot entities stay`() {
    val chain = addTripleChain(builder, topName = "top-1")
    val oldMidId = chain.mid.symbolicId
    val oldBotManyId = chain.botMany.symbolicId
    val oldBotSingleId = chain.botSingle.symbolicId
    val replacement = builder.toSnapshot().toBuilder()
    val newTop = replacement addEntity TripleTopEntity("top-2", MySource)
    val replacementMid = checkNotNull(oldMidId.resolve(replacement))
    reparentTripleMid(replacement, replacementMid, newTop)

    assertNoErrorLogged {
      builder.replaceBySource({ it == MySource }, replacement)
    }

    val newTopId = newTop.symbolicId
    val newMidId = TripleMidId(chain.mid.name, newTopId)
    val newBotManyId = TripleBotManyId(chain.botMany.name, newMidId)
    val newBotSingleId = TripleBotSingleId(chain.botSingle.name, newMidId)
    assertNull(oldMidId.resolve(builder))
    assertNull(oldBotManyId.resolve(builder))
    assertNull(oldBotSingleId.resolve(builder))
    assertTripleChainIds(builder, newTopId, newMidId, newBotManyId, newBotSingleId)
    builder.assertConsistency()
  }

  @Test
  fun `applyChangesFrom updates triple chain when project is added before reparenting`() {
    applyTripleChainChanges(addProjectBeforeReparenting = true)
  }

  @Test
  fun `applyChangesFrom updates triple chain when project is added after reparenting`() {
    applyTripleChainChanges(addProjectBeforeReparenting = false)
  }

  private fun applyTripleChainChanges(addProjectBeforeReparenting: Boolean) {
    val source = createEmptyBuilder()
    val chain = addTripleChain(source, topName = "top-1")
    val oldMidId = chain.mid.symbolicId
    val oldBotManyId = chain.botMany.symbolicId
    val oldBotSingleId = chain.botSingle.symbolicId
    val snapshot = source.toSnapshot()
    val diff = snapshot.toBuilder()
    val diffMid = checkNotNull(oldMidId.resolve(diff))
    val newTop = diff addEntity TripleTopEntity("top-2", MySource)

    if (addProjectBeforeReparenting) {
      addTripleBotMany(diff, diffMid, "bot-new")
      reparentTripleMid(diff, diffMid, newTop)
    }
    else {
      val movedMid = reparentTripleMid(diff, diffMid, newTop)
      addTripleBotMany(diff, movedMid, "bot-new")
    }

    val target = snapshot.toBuilder() as MutableEntityStorageImpl
    target.applyChangesFrom(diff)

    val newTopId = newTop.symbolicId
    val newMidId = TripleMidId(chain.mid.name, newTopId)
    val newBotManyId = TripleBotManyId(chain.botMany.name, newMidId)
    val newBotSingleId = TripleBotSingleId(chain.botSingle.name, newMidId)
    val newBotId = TripleBotManyId("bot-new", newMidId)
    assertNull(oldMidId.resolve(target))
    assertNull(oldBotManyId.resolve(target))
    assertNull(oldBotSingleId.resolve(target))
    assertNull(TripleBotManyId("bot-new", oldMidId).resolve(target))
    assertTripleChainIds(target, newTopId, newMidId, newBotManyId, newBotSingleId)
    assertEquals(newBotId, newBotId.resolve(target)?.symbolicId)
    assertEquals(newMidId, newBotId.resolve(target)?.parent?.symbolicId)
    target.assertConsistency()
  }

  @Test
  fun `reparent triple mid via parent modifier onto colliding child replaces duplicate symbolic id`() {
    val chain1 = addTripleChain(builder, topName = "top-1", midName = "mid", botManyName = "bot-many-1", botSingleName = "bot-single-1")
    val chain2 = addTripleChain(builder, topName = "top-2", midName = "mid", botManyName = "bot-many-2", botSingleName = "bot-single-2")

    val midBuilder = run {
      var result: TripleMidEntityBuilder? = null
      builder.modifyTripleTopEntity(chain1.top) {
        result = midChildren.single()
      }
      checkNotNull(result)
    }

    assertErrorLogged<SymbolicIdAlreadyExistsException> {
      builder.modifyTripleTopEntity(chain2.top) { midChildren += midBuilder }
    }

    val newMidId = TripleMidId("mid", chain2.top.symbolicId)
    val newBotManyId = TripleBotManyId("bot-many-1", newMidId)
    val newBotSingleId = TripleBotSingleId("bot-single-1", newMidId)
    assertNull(chain1.mid.symbolicId.resolve(builder))
    assertNull(TripleBotManyId("bot-many-2", newMidId).resolve(builder))
    assertNull(TripleBotSingleId("bot-single-2", newMidId).resolve(builder))
    assertTripleChainIds(builder, chain2.top.symbolicId, newMidId, newBotManyId, newBotSingleId)
    builder.assertConsistency()
  }

  @Test
  fun `reparent triple mid via parent modifier tracks changed soft links in changeLog`() {
    val chain = addTripleChain(builder, topName = "top-1")
    val newTop = builder addEntity TripleTopEntity("top-2", MySource)
    val diff = builder.toSnapshot().toBuilder() as MutableEntityStorageImpl
    val diffTop1 = checkNotNull(chain.top.symbolicId.resolve(diff))
    val diffTop2 = checkNotNull(newTop.symbolicId.resolve(diff))

    val midBuilder = run {
      var result: TripleMidEntityBuilder? = null
      diff.modifyTripleTopEntity(diffTop1) {
        result = midChildren.single()
      }
      checkNotNull(result)
    }
    diff.modifyTripleTopEntity(diffTop2) { midChildren += midBuilder }

    val newMidId = TripleMidId(chain.mid.name, newTop.symbolicId)
    assertTrue(newTop.symbolicId in diff.changeLog.addedSymbolicIds())
    assertTrue(chain.top.symbolicId in diff.changeLog.removedSymbolicIds())
    assertTrue(newMidId in diff.changeLog.addedSymbolicIds())
    assertTrue(chain.mid.symbolicId in diff.changeLog.removedSymbolicIds())
    assertTrue(diff.indexes.softLinks.addedValues().isEmpty())
    assertTrue(diff.indexes.softLinks.removedValues().isEmpty())
    diff.assertConsistency()
  }

  @Test
  fun `reentrant modifyEntity on same child keeps modification tracking active`() {
    val chain = addTripleChain(builder, topName = "top-1")
    val newTop = builder addEntity TripleTopEntity("top-2", MySource)
    val oldMidId = chain.mid.symbolicId
    val oldBotManyId = chain.botMany.symbolicId
    val oldBotSingleId = chain.botSingle.symbolicId

    val movedMid = builder.modifyTripleMidEntity(chain.mid) outer@{
      builder.modifyTripleMidEntity(chain.mid) inner@{
        this@inner.name = "mid-inner"
      }
      this@outer.name = "mid-outer"
      builder.modifyTripleTopEntity(newTop) modTop@{
        this@outer.parent = this@modTop
      }
    }

    val newMidId = TripleMidId("mid-outer", newTop.symbolicId)
    val newBotManyId = TripleBotManyId(chain.botMany.name, newMidId)
    val newBotSingleId = TripleBotSingleId(chain.botSingle.name, newMidId)
    assertEquals(newMidId, movedMid.symbolicId)
    assertNull(oldMidId.resolve(builder))
    assertNull(TripleMidId("mid-inner", chain.top.symbolicId).resolve(builder))
    assertNull(oldBotManyId.resolve(builder))
    assertNull(oldBotSingleId.resolve(builder))
    assertTripleChainIds(builder, newTop.symbolicId, newMidId, newBotManyId, newBotSingleId)
    builder.assertConsistency()
  }
}
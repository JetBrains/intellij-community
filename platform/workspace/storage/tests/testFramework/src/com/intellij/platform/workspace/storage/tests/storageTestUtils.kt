// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.platform.workspace.storage.tests

import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.ImmutableEntityStorage
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.impl.ImmutableEntityStorageImpl
import com.intellij.platform.workspace.storage.impl.MutableEntityStorageImpl
import com.intellij.platform.workspace.storage.impl.assertConsistency
import org.jetbrains.annotations.ApiStatus

fun EntityStorage.checkConsistency() {
  if (this is ImmutableEntityStorageImpl) {
    this.assertConsistency()
    return
  }

  if (this is MutableEntityStorageImpl) {
    this.assertConsistency()
    return
  }
}

fun createEmptyBuilder(): MutableEntityStorageImpl {
  return MutableEntityStorageImpl(ImmutableEntityStorageImpl.EMPTY)
}

fun createBuilderFrom(storage: EntityStorage): MutableEntityStorageImpl {
  val immutable = when (storage) {
    is ImmutableEntityStorage -> storage
    is MutableEntityStorage -> storage.toSnapshot()
    else -> error("Unexpected storage: $storage")
  }
  return MutableEntityStorageImpl(immutable as ImmutableEntityStorageImpl)
}

@ApiStatus.Obsolete
/**
 * This function was created to simplify IJPL-583 refactoring. It should not be used in code anymore
 */
fun <T: WorkspaceEntity.Builder<M>, M: WorkspaceEntity> M.builderFrom(from: MutableEntityStorage): T {
  val pointer = this.createPointer<M>()
  val entityFromBuilder = pointer.resolve(from)!!
  var thief: T? = null
  from.modifyEntity(WorkspaceEntity.Builder::class.java, entityFromBuilder) {
    thief = this as T
  }
  return thief!!
}

// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.url

import com.intellij.platform.workspace.storage.WorkspaceEntity

public interface VirtualFileUrlIndex {
  /**
   * Search for [WorkspaceEntity] which contain required [VirtualFileUrl] in any of its 
   * [@IndexVfu][com.intellij.platform.workspace.storage.annotations.IndexVfu] properties.
   * @return a sequence of entities which contain required [VirtualFileUrl]
   */
  public fun findEntitiesByUrl(fileUrl: VirtualFileUrl): Sequence<WorkspaceEntity>
}

public interface MutableVirtualFileUrlIndex : VirtualFileUrlIndex {
  /**
   * Manual add association of certain `WorkspaceEntity` with `VirtualFileUrl`s.
   * @param entity which should be associated with this `virtualFileUrl`
   * @param virtualFileUrls virtual file urls which should be associated with the entity.
   */
  public fun index(entity: WorkspaceEntity.Builder<out WorkspaceEntity>, virtualFileUrls: Set<VirtualFileUrl>)

  @Deprecated("Use [index] method with [Set] of [VirtualFileUrl] and no [propertyName]", ReplaceWith("index(entity, setOfNotNull(virtualFileUrl))"))
  public fun index(entity: WorkspaceEntity.Builder<out WorkspaceEntity>, propertyName: String, virtualFileUrl: VirtualFileUrl?) {
    index(entity, setOfNotNull(virtualFileUrl))
  }
}
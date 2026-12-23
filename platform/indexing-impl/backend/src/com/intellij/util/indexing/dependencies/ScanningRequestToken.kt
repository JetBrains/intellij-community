// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing.dependencies

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileWithId
import com.intellij.openapi.vfs.newvfs.persistent.PersistentFS
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting

@ApiStatus.Internal
abstract class ScanningRequestToken {
  @Volatile
  private var successful = true
  abstract val appIndexingDependencies: AppIndexingDependenciesToken
  abstract fun getFileIndexingStamp(file: VirtualFile): FileIndexingStamp
  fun markUnsuccessful() {
    successful = false
  }

  fun isSuccessful() = successful
}

internal object RequestFullHeavyScanningToken : ScanningRequestToken() {
  override fun getFileIndexingStamp(file: VirtualFile): FileIndexingStamp {
    throw IllegalStateException("This token is a marker. It should not be used.")
  }

  override val appIndexingDependencies: AppIndexingDependenciesToken
    get() = throw IllegalStateException("This token is a marker. It should not be used.")
}


@ApiStatus.Internal
@VisibleForTesting
class WriteOnlyScanningRequestTokenImpl(appIndexingDependencies: AppIndexingDependenciesToken, private val forceCheckingForOutdatedIndexesUsingFileModCount: Boolean) : ScanningRequestToken() {
  override val appIndexingDependencies: AppIndexingDependenciesToken = appIndexingDependencies
  override fun getFileIndexingStamp(file: VirtualFile): FileIndexingStamp {
    if (file !is VirtualFileWithId) return ProjectIndexingDependenciesService.NULL_STAMP
    val fileStamp = PersistentFS.getInstance().getModificationCount(file)
    return getFileIndexingStamp(fileStamp)
  }

  @VisibleForTesting
  fun getFileIndexingStamp(fileStamp: Int): FileIndexingStamp {
    return WriteOnlyFileIndexingStampImpl.create(this@WriteOnlyScanningRequestTokenImpl.appIndexingDependencies.toInt(), fileStamp, forceCheckingForOutdatedIndexesUsingFileModCount)
  }
}


@ApiStatus.Internal
@VisibleForTesting
class ReadWriteScanningRequestTokenImpl(
  override val appIndexingDependencies: AppIndexingDependenciesToken,
  private val forceCheckingForOutdatedIndexesUsingFileModCount: Boolean
) : ScanningRequestToken() {
  override fun getFileIndexingStamp(file: VirtualFile): FileIndexingStamp {
    if (file !is VirtualFileWithId) return ProjectIndexingDependenciesService.NULL_STAMP
    val fileStamp = PersistentFS.getInstance().getModificationCount(file)
    return getFileIndexingStamp(fileStamp)
  }

  @VisibleForTesting
  fun getFileIndexingStamp(fileStamp: Int): FileIndexingStamp {
    return ReadWriteFileIndexingStampImpl.create(this@ReadWriteScanningRequestTokenImpl.appIndexingDependencies.toInt(), fileStamp, forceCheckingForOutdatedIndexesUsingFileModCount)
  }
}
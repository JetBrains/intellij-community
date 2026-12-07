// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.application.writeAction
import com.intellij.openapi.progress.Cancellation
import com.intellij.openapi.util.io.BufferExposingByteArrayOutputStream
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jetbrains.annotations.ApiStatus
import java.io.OutputStream
import java.nio.file.Path

/** A save session that can share a VFS write action with other sessions in the batch. */
internal interface StorageSaveSession : SaveSession {
  /** Prepares content and queues operations on [fileWriter]. Leave changes to storage and its cached state to the queued operations. */
  suspend fun prepareSave(fileWriter: StorageFileWriter)

  override suspend fun save(events: MutableList<VFileEvent>?) {
    saveStorageSessions(listOf(this), events) { _, error -> throw error }
  }
}

/**
 * Prepares the batch before it applies changes to storage.
 * Runs deferred operations before it applies the pending VFS operations in one write action.
 *
 * Pass a non-null [events] list to request VFS events.
 * When `ide.configuration.store.use.legacy.nio.write` is true, local NIO operations add synthetic events to the list.
 * With the key at its default value of false, the VFS publishes events for local storage operations directly.
 */
internal suspend fun saveStorageSessions(
  sessions: Collection<SaveSession>,
  events: MutableList<VFileEvent>?,
  reportError: (SaveSession, Exception) -> Unit,
) {
  val useVfs = events != null && !RegistryManager.getInstanceAsync().`is`("ide.configuration.store.use.legacy.nio.write")
  val prepared = sessions.mapNotNull { session ->
    saveStep(session, reportError) {
      val writer = when {
        events == null -> NioStorageFileWriter()
        useVfs -> VfsStorageFileWriter()
        else -> RefreshingNioStorageFileWriter(events)
      }
      if (session is StorageSaveSession) {
        session.prepareSave(writer)
      }
      else {
        writer.defer { session.save(events) }
      }
      session to writer
    }
  }

  currentCoroutineContext().ensureActive()
  val vfsWrites = prepared.mapNotNull { (session, writer) ->
    saveStep(session, reportError) {
      writer.runDeferredActions()
      if (writer is VfsStorageFileWriter && writer.hasPendingWrites) {
        session to writer
      }
      else {
        writer.complete()
        null
      }
    }
  }
  applyVfsStorageWrites(vfsWrites, reportError)
}

/** Reports a session failure and returns null. Control flow exceptions propagate to the caller. */
private inline fun <T> saveStep(
  session: SaveSession,
  reportError: (SaveSession, Exception) -> Unit,
  action: () -> T,
): T? {
  return try {
    action()
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    reportError(session, e)
    null
  }
}

/**
 * Queues file operations and completion callbacks for one [SaveSession].
 *
 * 1. During preparation, [write] buffers the content. Both [write] and [delete] queue the file operation.
 * 2. After all sessions finish preparation, [saveStorageSessions] runs each writer's deferred actions in queue order.
 *    These include NIO operations and actions from [defer]. A deferred action can queue more work.
 *    If the session succeeds and has no pending VFS operations, its [afterSave] callbacks run at this point.
 * 3. The batch refreshes missing VFS entries, then applies the pending VFS operations in one shared write action.
 *    Each operation resolves its current path when it runs.
 * 4. After the write action ends, each session whose VFS operations succeeded runs its [afterSave] callbacks in registration order.
 */
@ApiStatus.Internal
abstract class StorageFileWriter internal constructor() {
  private val deferredActions = ArrayDeque<suspend () -> Unit>()
  private val completionActions = ArrayList<() -> Unit>()

  /** Queues an operation to run after all sessions prepare and before the shared VFS write action. */
  fun defer(action: suspend () -> Unit) {
    deferredActions.add(action)
  }

  /** Serializes the content into a buffer now and queues the write. The write resolves [file] again when it runs. */
  internal fun write(file: () -> Path, requestor: StorageManagerFileWriteRequestor, writeContent: (OutputStream) -> Unit) {
    val content = BufferExposingByteArrayOutputStream(1024)
    writeContent(content)
    queueWrite(file, requestor, content)
  }

  internal abstract fun queueWrite(file: () -> Path, requestor: StorageManagerFileWriteRequestor, content: BufferExposingByteArrayOutputStream)

  /** Queues deletion of the path that [file] supplies when the operation runs. Set [recursive] to allow directory deletion. */
  internal abstract fun delete(file: () -> Path, requestor: StorageManagerFileWriteRequestor, recursive: Boolean = false)

  /** Queues a callback to run after this session applies all its file operations successfully. */
  internal fun afterSave(action: () -> Unit) {
    completionActions.add(action)
  }

  internal suspend fun runDeferredActions() {
    while (deferredActions.isNotEmpty()) {
      deferredActions.removeFirst().invoke()
    }
  }

  /** Runs completion callbacks outside the VFS write action. */
  internal fun complete() {
    for (action in completionActions) {
      action()
    }
  }
}

/** Applies all prepared VFS operations in one write action. Runs completion callbacks and reports failures outside the write action. */
private suspend fun applyVfsStorageWrites(
  writes: List<Pair<SaveSession, VfsStorageFileWriter>>,
  reportError: (SaveSession, Exception) -> Unit,
) {
  val prepared = writes.filter { (session, writer) ->
    saveStep(session, reportError, writer::refreshVfsEntries) != null
  }
  if (prepared.isEmpty()) {
    return
  }

  val applied = ArrayList<Pair<SaveSession, VfsStorageFileWriter>>(prepared.size)
  val failures = ArrayList<Pair<SaveSession, Exception>>()
  val collectError: (SaveSession, Exception) -> Unit = { session, error -> failures.add(session to error) }
  try {
    writeAction {
      Cancellation.withNonCancelableSection().use {
        for (save in prepared) {
          val (session, writer) = save
          saveStep(session, collectError) {
            writer.applyVfsWrites()
            applied.add(save)
          }
        }
      }
    }
  }
  finally {
    for ((session, writer) in applied) {
      saveStep(session, collectError, writer::complete)
    }
    for ((session, error) in failures) {
      reportError(session, error)
    }
  }
}

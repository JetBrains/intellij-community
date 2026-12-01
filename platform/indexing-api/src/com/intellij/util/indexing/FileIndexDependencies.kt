// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.util.indexing

import com.intellij.openapi.util.Key
import org.jetbrains.annotations.ApiStatus

/**
 * A typed key of one value in [FileIndexDependencies].
 *
 * Two keys are equal when they are the same instance. The hash of a key is the hash of its [name],
 * so the hash of a [FileIndexDependencies] stays stable across sessions.
 */
@ApiStatus.Internal
class FileIndexDependencyKey<T : Any> private constructor(val name: String) {
  companion object {
    @JvmStatic
    fun <T : Any> create(name: String): FileIndexDependencyKey<T> = FileIndexDependencyKey(name)
  }

  override fun equals(other: Any?): Boolean = this === other

  override fun hashCode(): Int = name.hashCode()

  override fun toString(): String = name
}

/**
 * The workspace values the index of one file depends on.
 *
 * An index infrastructure derives the values from its workspace model, hashes them into the
 * indexing metadata of the file, and re-indexes the file when the hash changes. It then exposes
 * the values on the file under [FILE_KEY]. An indexer that finds [FILE_KEY] on a file must answer
 * from these values alone and must not read the workspace, or the index would depend on state the
 * hash does not cover.
 *
 * A value must have a hash that is stable across sessions: a string id or a primitive, not an
 * object with an identity hash.
 */
@ApiStatus.Internal
class FileIndexDependencies(private val map: Map<FileIndexDependencyKey<*>, Any>) {
  companion object {
    @JvmField
    val EMPTY: FileIndexDependencies = FileIndexDependencies(emptyMap())

    /** See [FileIndexDependencies]: the values of a file under indexing, as user data on its virtual file. */
    @JvmField
    val FILE_KEY: Key<FileIndexDependencies> = Key.create("indexing.file.dependencies")
  }

  @Suppress("UNCHECKED_CAST")
  operator fun <T : Any> get(key: FileIndexDependencyKey<T>): T? = map[key] as T?

  override fun equals(other: Any?): Boolean = other is FileIndexDependencies && other.map == map

  override fun hashCode(): Int = map.hashCode()

  override fun toString(): String = "FileIndexDependencies($map)"
}

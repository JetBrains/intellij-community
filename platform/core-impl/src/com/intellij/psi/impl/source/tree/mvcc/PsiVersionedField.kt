// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree.mvcc

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Contract

/**
 * A set of operations on a field that keeps one value per PSI version, with the semantics of [VersionedPsiReference].
 *
 * This class is needed to implement extreme memory savings for an MVCC-aware data structure -- see [com.intellij.psi.impl.source.tree.TreeElement]
 */
@ApiStatus.Internal
object PsiVersionedField {
  /**
   * Returns the value of the field content [stored] for the current PSI version.
   */
  @JvmStatic
  @Contract(pure = true)
  fun <T> get(stored: Any?, ownerVersion: Long): T? {
    if (stored == null) return null
    return get(stored, ownerVersion, InternalPsiVersioning.getCurrentPsiVersion())
  }

  @JvmStatic
  @Contract(pure = true)
  fun <T> get(stored: Any?, ownerVersion: Long, queryVersion: Long): T? {
    val value = when (stored) {
      null -> null
      is VersionedPayloadMap -> stored.lowerBound(queryVersion)
      else -> stored.takeIf { isReachable(ownerVersion, queryVersion) }
    }
    @Suppress("UNCHECKED_CAST")
    return value as T?
  }

  /**
   * Returns the field content after [newValue] is stored for [versionOfNewValue], or [storedCurrently] itself when nothing changes.
   *
   * A `null` for a version that is not [associatedStoredVersion] always gets an explicit entry.
   * A computation at an older version can store a value later, and the explicit `null` hides that value from [versionOfNewValue].
   */
  @JvmStatic
  @Contract(pure = true)
  fun craftNewValue(storedCurrently: Any?, associatedStoredVersion: Long, versionOfNewValue: Long, newValue: Any?): Any? {
    return when {
      storedCurrently is VersionedPayloadMap -> storedCurrently.insert(versionOfNewValue, newValue) ?: storedCurrently
      versionOfNewValue == associatedStoredVersion -> newValue
      storedCurrently === newValue && newValue != null && isReachable(associatedStoredVersion, versionOfNewValue) -> storedCurrently
      else -> VersionedPayloadMap.create(associatedStoredVersion, storedCurrently, versionOfNewValue, newValue)
    }
  }

  /**
   * Returns `true` when the field content [stored] holds an explicit `null` for [version].
   *
   * Then no store for an older version can make a value visible in [version].
   */
  @JvmStatic
  @Contract(pure = true)
  fun isErasedFor(stored: Any?, ownerVersion: Long, version: Long): Boolean {
    return when (stored) {
      null -> version == ownerVersion
      is VersionedPayloadMap -> stored.explicitlyRemoved(version)
      else -> false
    }
  }

  /**
   * Returns `true` when the field content [stored] is a map, so the owner must register itself for the cleanup.
   */
  @JvmStatic
  fun needsCleanup(stored: Any?): Boolean = stored is VersionedPayloadMap

  /**
   * Returns the field content without the versions that no live version can reach, or [stored] itself when nothing changes.
   *
   * When one version stays, the field holds its value directly if each live version that reaches it also reaches [ownerVersion].
   */
  @JvmStatic
  @Contract(pure = true)
  fun craftCleanedUp(stored: Any?, ownerVersion: Long, minVersion: Long): Any? {
    if (stored !is VersionedPayloadMap) {
      return stored
    }
    val map = stored.cleanupStaleVersions(minVersion) ?: stored
    return when (map.size()) {
      0 -> null
      1 -> {
        val version = map.firstVersion()
        val isDirect = version == ownerVersion || (isReachable(ownerVersion, version) && isReachable(version, minVersion))
        if (isDirect) map.lowerBound(version) else map
      }
      else -> map
    }
  }
}

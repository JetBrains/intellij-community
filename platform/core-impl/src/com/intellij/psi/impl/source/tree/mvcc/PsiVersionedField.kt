// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree.mvcc

import com.intellij.util.containers.VarHandleWrapper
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
   * Returns the value of the field content [stored] of [owner] for the current PSI version.
   *
   * @throws VersionedPsiConsistencyException when the field has no value for this version
   */
  @JvmStatic
  fun <T : Any> getRequired(stored: Any?, owner: Any, ownerVersion: Long): T {
    return getRequired(stored, owner, ownerVersion, InternalPsiVersioning.getCurrentPsiVersion())
  }

  /**
   * Returns the value of the field content [stored] of [owner] for [queryVersion].
   *
   * @throws VersionedPsiConsistencyException when the field has no value for [queryVersion]
   */
  @JvmStatic
  fun <T : Any> getRequired(stored: Any?, owner: Any, ownerVersion: Long, queryVersion: Long): T {
    return get<T>(stored, ownerVersion, queryVersion) ?: throw missingValueException(stored, owner, ownerVersion, queryVersion)
  }

  private fun missingValueException(stored: Any?, owner: Any, ownerVersion: Long, queryVersion: Long): VersionedPsiConsistencyException {
    // `toString` of a PSI element can read the same field, so the message identifies the owner by its class and identity hash code
    val ownerId = "${owner.javaClass.name}@${System.identityHashCode(owner)}"
    val reason = when {
      isReachable(ownerVersion, queryVersion) -> "The field has no value for this version (stored: ${stored?.javaClass?.name})."
      else -> "This version cannot see the version that created the object. " +
              "Get the object again in the PSI version that reads it."
    }
    return VersionedPsiConsistencyException.MissingValue(
      "$ownerId was created in the PSI version $ownerVersion, but it is read in the PSI version $queryVersion. $reason"
    )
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
   * Returns the field content after [newValue] is stored for [versionOfNewValue], or [storedCurrently] itself when nothing changes.
   *
   * Drops stale versions below [minVersion] first, and stores a non-null [newValue] directly when [minVersion] already covers [versionOfNewValue].
   */
  @JvmStatic
  @Contract(pure = true)
  fun craftNewValue(
    storedCurrently: Any?,
    associatedStoredVersion: Long,
    versionOfNewValue: Long,
    newValue: Any?,
    minVersion: Long,
  ): Any? {
    val cleaned = if (storedCurrently is VersionedPayloadMap) {
      craftCleanedUp(storedCurrently, associatedStoredVersion, minVersion)
    }
    else {
      storedCurrently
    }
    if (cleaned !is VersionedPayloadMap &&
        newValue != null &&
        isReachable(associatedStoredVersion, versionOfNewValue) &&
        isReachable(versionOfNewValue, minVersion)) {
      return newValue
    }
    return craftNewValue(cleaned, associatedStoredVersion, versionOfNewValue, newValue)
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
   * Stores [value] for the current PSI version in the field of [owner] that [handle] accesses, and returns the previous value of this version.
   *
   * Registers [owner] for cleanup when the field holds a map.
   */
  @JvmStatic
  fun <T> set(handle: VarHandleWrapper, owner: PsiVersionCleanable, ownerVersion: Long, value: T?): T? {
    return set(handle, owner, ownerVersion, InternalPsiVersioning.getCurrentPsiVersion(), value)
  }

  /**
   * Stores [value] for [version] in the field of [owner] that [handle] accesses, and returns the previous value of [version].
   *
   * Registers [owner] for cleanup when the field holds a map.
   */
  @JvmStatic
  fun <T> set(handle: VarHandleWrapper, owner: PsiVersionCleanable, ownerVersion: Long, version: Long, value: T?): T? {
    val minVersion = InternalPsiVersioning.PsiVersionRegistry.instance.minVersionForCleaning()
    while (true) {
      val stored = handle.getVolatile(owner)
      val updated = craftNewValue(stored, ownerVersion, version, value, minVersion)
      if (updated === stored) {
        return value
      }
      if (handle.compareAndSet(owner, stored, updated)) {
        recordCleanupIfNeeded(owner, updated)
        return get(stored, ownerVersion, version)
      }
    }
  }

  /**
   * Returns the value of the current PSI version in the field of [owner] that [handle] accesses.
   * When the field has no value for this version, stores [value] and returns it.
   */
  @JvmStatic
  fun <T : Any> getOrPut(handle: VarHandleWrapper, owner: PsiVersionCleanable, ownerVersion: Long, value: T): T {
    return getOrPut(handle, owner, ownerVersion, InternalPsiVersioning.getCurrentPsiVersion(), value)
  }

  /**
   * Returns the value of [version] in the field of [owner] that [handle] accesses.
   * When the field has no value for [version], stores [value] and returns it.
   */
  @JvmStatic
  fun <T : Any> getOrPut(handle: VarHandleWrapper, owner: PsiVersionCleanable, ownerVersion: Long, version: Long, value: T): T {
    val minVersion = InternalPsiVersioning.PsiVersionRegistry.instance.minVersionForCleaning()
    while (true) {
      val stored = handle.getVolatile(owner)
      val existing = get<T>(stored, ownerVersion, version)
      if (existing != null) {
        return existing
      }
      val updated = craftNewValue(stored, ownerVersion, version, value, minVersion)
      if (updated === stored) {
        return value
      }
      if (handle.compareAndSet(owner, stored, updated)) {
        recordCleanupIfNeeded(owner, updated)
        return value
      }
    }
  }

  private fun recordCleanupIfNeeded(owner: PsiVersionCleanable, stored: Any?) {
    if (needsCleanup(stored)) {
      InternalPsiVersioning.recordVersionedChange(owner)
    }
  }

  /**
   * Removes stale versions below [minVersion] from the field of [owner] that [handle] accesses.
   */
  @JvmStatic
  fun cleanUp(handle: VarHandleWrapper, owner: Any, ownerVersion: Long, minVersion: Long) {
    val current = handle.getVolatile(owner)
    if (current !is VersionedPayloadMap) {
      return
    }
    val cleaned = craftCleanedUp(current, ownerVersion, minVersion)
    if (cleaned !== current) {
      handle.compareAndSet(owner, current, cleaned)
    }
  }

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

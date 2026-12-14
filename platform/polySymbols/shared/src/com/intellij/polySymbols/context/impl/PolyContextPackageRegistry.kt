// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.util.SimpleModificationTracker
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Holds the packages that `PolyContext` watches: the `com.intellij.polySymbols.contextPackage` extensions,
 * and the dynamic registrations of the project.
 */
@Service(Service.Level.PROJECT)
internal class PolyContextPackageRegistry(private val project: Project, cs: CoroutineScope) {

  internal data class Registration(
    val packageManager: String,
    val name: String,
    val rescanOnChange: Boolean,
  ) {
    val key: String get() = packageKey(packageManager, name)
  }

  private val dynamicRegistrations = CopyOnWriteArrayList<Registration>()
  private val tracker = SimpleModificationTracker()

  @Volatile
  private var cache: Pair<Long, Map<String, Map<String, Registration>>>? = null

  init {
    PolyContextPackageExtensionPoint.EP_NAME.addChangeListener(cs) {
      onChange("a change of the contextPackage extensions")
    }
  }

  val modificationTracker: ModificationTracker
    get() = tracker

  fun register(packageManager: String, name: String, rescanOnChange: Boolean, parentDisposable: Disposable) {
    val registration = Registration(packageManager, name, rescanOnChange)
    // Register the disposer first. If the parent is disposed, the call throws, and the registration does not stay.
    Disposer.register(parentDisposable) {
      dynamicRegistrations.remove(registration)
      onChange("the end of the registration of ${registration.key}")
    }
    dynamicRegistrations.add(registration)
    onChange("the registration of ${registration.key}")
  }

  /**
   * The split-mode frontend gets the versions of the registered packages,
   * so a change of the registrations must send the data again.
   */
  private fun onChange(reason: String) {
    tracker.incModificationCount()
    notifyPolyContextMayHaveChanged(project, reason)
  }

  fun find(packageManager: String, name: String): Registration? =
    registrations()[packageManager]?.get(name)

  fun getPackageNames(packageManager: String): Set<String> =
    registrations()[packageManager]?.keys ?: emptySet()

  fun getAll(): List<Registration> =
    registrations().values.flatMap { it.values }

  private fun registrations(): Map<String, Map<String, Registration>> {
    val modificationCount = tracker.modificationCount
    cache?.takeIf { it.first == modificationCount }?.let { return it.second }
    val result = mutableMapOf<String, MutableMap<String, Registration>>()
    PolyContextPackageExtensionPoint.EP_NAME.extensionList.asSequence()
      .mapNotNull { ep ->
        Registration(ep.packageManager ?: return@mapNotNull null, ep.name ?: return@mapNotNull null, ep.rescanOnChange)
      }
      .plus(dynamicRegistrations)
      .forEach { registration ->
        result.getOrPut(registration.packageManager) { mutableMapOf() }
          .merge(registration.name, registration) { a, b -> if (a.rescanOnChange) a else b }
      }
    cache = Pair(modificationCount, result)
    return result
  }

  companion object {
    fun getInstance(project: Project): PolyContextPackageRegistry = project.service()

    fun packageKey(packageManager: String, name: String): String =
      "$packageManager:$name"
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplaceJavaStaticMethodWithKotlinAnalog", "ReplacePutWithAssignment")

package com.intellij.openapi.keymap.impl

import com.intellij.openapi.actionSystem.Shortcut
import com.intellij.openapi.actionSystem.impl.ActionManagerImpl
import com.intellij.openapi.actionSystem.impl.AddShortcutOperation
import com.intellij.openapi.actionSystem.impl.KeymapShortcutOperation
import com.intellij.openapi.actionSystem.impl.RemoveAllShortcutsOperation
import com.intellij.openapi.actionSystem.impl.RemoveShortcutOperation
import com.intellij.openapi.actionSystem.impl.TakeShortcutOperation
import com.intellij.openapi.actionSystem.impl.baseActionId

internal fun KeymapImpl.doInitShortcuts(
  operations: List<KeymapShortcutOperation>,
  actionIdToShortcuts: MutableMap<String, List<Shortcut>>,
  actionBinding: (String) -> String?,
  operationsProvider: (String) -> List<KeymapShortcutOperation>,
) {
  val changedShortcuts = mutableListOf<String>()
  val preTakeOverrides = if (!canModify) HashMap<String, List<Shortcut>?>() else null
  applyBaseOperations(operations = operations,
                      actionIdToShortcuts = actionIdToShortcuts,
                      actionBinding = actionBinding,
                      changedShortcuts = changedShortcuts,
                      preTakeOverrides = preTakeOverrides)
  if (!canModify) {
    applyTakeShortcutOperations(actionIdToShortcuts = actionIdToShortcuts,
                                actionBinding = actionBinding,
                                operationsProvider = operationsProvider,
                                changedShortcuts = changedShortcuts,
                                preTakeOverrides = preTakeOverrides!!)
  }

  cleanShortcutsCache()
  if (changedShortcuts.isNotEmpty()) {
    fireShortcutChanged(actionIds = changedShortcuts, fromSettings = false)
  }
}

internal fun KeymapImpl.applyDynamicBundledShortcutChangeImpl(
  addedOperations: List<KeymapShortcutOperation>,
  removedOperations: List<KeymapShortcutOperation>,
  targetVersion: Long,
  actionManager: ActionManagerImpl,
) {
  if (canModify) {
    return
  }
  val changedShortcuts: List<String>
  synchronized(shortcutsLock) {
    val currentMap = initializedShortcutsMap ?: return
    if (initOperationsVersion >= targetVersion) {
      return
    }
    val actionBinding = actionManager::getActionBinding
    val changes = ArrayList<String>()
    val preTakeOverrides = preTakeOwnShortcuts ?: HashMap()

    if (addedOperations.isNotEmpty()) {
      applyBaseOperations(operations = addedOperations,
                          actionIdToShortcuts = currentMap,
                          actionBinding = actionBinding,
                          changedShortcuts = changes,
                          preTakeOverrides = preTakeOverrides)
    }
    if (removedOperations.isNotEmpty()) {
      reconstructActions(actionIds = removedOperations.mapNotNullTo(LinkedHashSet()) { it.baseActionId },
                         remainingOperations = actionManager.getKeymapPendingOperations(name),
                         actionIdToShortcuts = currentMap,
                         actionBinding = actionBinding,
                         changedShortcuts = changes,
                         preTakeOverrides = preTakeOverrides)
    }
    applyTakeShortcutOperations(actionIdToShortcuts = currentMap,
                                actionBinding = actionBinding,
                                operationsProvider = actionManager::getKeymapPendingOperations,
                                changedShortcuts = changes,
                                preTakeOverrides = preTakeOverrides)
    initOperationsVersion = targetVersion
    changedShortcuts = changes
  }
  if (changedShortcuts.isNotEmpty()) {
    cleanShortcutsCache()
    fireShortcutChanged(actionIds = changedShortcuts, fromSettings = false)
  }
}

internal fun KeymapImpl.applyBaseOperations(
  operations: List<KeymapShortcutOperation>,
  actionIdToShortcuts: MutableMap<String, List<Shortcut>>,
  actionBinding: (String) -> String?,
  changedShortcuts: MutableList<String>,
  preTakeOverrides: MutableMap<String, List<Shortcut>?>?,
) {
  for (operation in operations) {
    when (operation) {
      is RemoveShortcutOperation -> {
        doRemoveShortcut(actionId = operation.actionId,
                         toDelete = operation.shortcut,
                         actionIdToShortcuts = actionIdToShortcuts,
                         actionBinding = actionBinding)
        if (preTakeOverrides != null) {
          recordPreTakeShortcutRemoved(actionId = operation.actionId,
                                       shortcut = operation.shortcut,
                                       actionIdToShortcuts = actionIdToShortcuts,
                                       actionBinding = actionBinding,
                                       preTakeOverrides = preTakeOverrides,
                                       recordInheritedRemoval = true)
        }
        changedShortcuts.add(operation.actionId)
      }
      is RemoveAllShortcutsOperation -> {
        removeAllActionShortcuts(actionId = operation.actionId, actionIdToShortcuts = actionIdToShortcuts, actionBinding = actionBinding)
        if (preTakeOverrides != null) {
          recordPreTakeAllShortcutsRemoved(actionId = operation.actionId,
                                           actionIdToShortcuts = actionIdToShortcuts,
                                           actionBinding = actionBinding,
                                           preTakeOverrides = preTakeOverrides,
                                           recordInheritedRemoval = true)
        }
        changedShortcuts.add(operation.actionId)
      }
      is AddShortcutOperation -> {
        doAddShortcut(actionId = operation.actionId,
                      shortcut = operation.shortcut,
                      actionIdToShortcuts = actionIdToShortcuts,
                      actionBinding = actionBinding)
        if (preTakeOverrides != null) {
          recordPreTakeShortcutAdded(actionId = operation.actionId,
                                     shortcut = operation.shortcut,
                                     actionIdToShortcuts = actionIdToShortcuts,
                                     actionBinding = actionBinding,
                                     preTakeOverrides = preTakeOverrides)
        }
        changedShortcuts.add(operation.actionId)
      }
      is TakeShortcutOperation -> {
        // Handled in pass 2 after all base shortcut operations are applied.
      }
    }
  }
}

internal fun KeymapImpl.updatePreTakeShortcutsOnAdd(
  actionId: String,
  shortcut: Shortcut,
  actionIdToShortcuts: Map<String, List<Shortcut>>,
  actionBinding: (String) -> String?,
) {
  updatePreTakeOwnShortcuts { preTake ->
    recordPreTakeShortcutAdded(actionId = actionId,
                               shortcut = shortcut,
                               actionIdToShortcuts = actionIdToShortcuts,
                               actionBinding = actionBinding,
                               preTakeOverrides = preTake)
  }
}

internal fun KeymapImpl.updatePreTakeShortcutsOnRemove(
  actionId: String,
  toDelete: Shortcut,
  actionIdToShortcuts: Map<String, List<Shortcut>>,
  actionBinding: (String) -> String?,
) {
  updatePreTakeOwnShortcuts { preTake ->
    recordPreTakeShortcutRemoved(actionId = actionId,
                                 shortcut = toDelete,
                                 actionIdToShortcuts = actionIdToShortcuts,
                                 actionBinding = actionBinding,
                                 preTakeOverrides = preTake,
                                 recordInheritedRemoval = false)
  }
}

internal fun KeymapImpl.updatePreTakeShortcutsOnRemoveAll(
  actionId: String,
  actionIdToShortcuts: Map<String, List<Shortcut>>,
  actionBinding: (String) -> String?,
) {
  updatePreTakeOwnShortcuts { preTake ->
    recordPreTakeAllShortcutsRemoved(actionId = actionId,
                                     actionIdToShortcuts = actionIdToShortcuts,
                                     actionBinding = actionBinding,
                                     preTakeOverrides = preTake,
                                     recordInheritedRemoval = false)
  }
}

internal fun KeymapImpl.clearPreTakeOwnShortcuts(actionId: String) {
  if (preTakeOwnShortcuts == null) {
    return
  }
  synchronized(shortcutsLock) {
    val preTake = preTakeOwnShortcuts ?: return
    preTake.remove(actionId)
    if (preTake.isEmpty()) {
      preTakeOwnShortcuts = null
    }
  }
}

private inline fun KeymapImpl.updatePreTakeOwnShortcuts(block: (MutableMap<String, List<Shortcut>?>) -> Unit) {
  if (!canModify && preTakeOwnShortcuts != null) {
    synchronized(shortcutsLock) {
      preTakeOwnShortcuts?.let(block)
    }
  }
}

private fun KeymapImpl.recordPreTakeShortcutAdded(
  actionId: String,
  shortcut: Shortcut,
  actionIdToShortcuts: Map<String, List<Shortcut>>,
  actionBinding: (String) -> String?,
  preTakeOverrides: MutableMap<String, List<Shortcut>?>,
) {
  if (preTakeOverrides.containsKey(actionId)) {
    val preTake = getPreTakeShortcuts(actionId, actionIdToShortcuts, actionBinding, preTakeOverrides)
    if (shortcut !in preTake) {
      preTakeOverrides.put(actionId, java.util.List.copyOf(preTake + shortcut))
    }
  }
}

private fun KeymapImpl.recordPreTakeShortcutRemoved(
  actionId: String,
  shortcut: Shortcut,
  actionIdToShortcuts: Map<String, List<Shortcut>>,
  actionBinding: (String) -> String?,
  preTakeOverrides: MutableMap<String, List<Shortcut>?>,
  recordInheritedRemoval: Boolean,
) {
  val shouldRecord = preTakeOverrides.containsKey(actionId) ||
                     (recordInheritedRemoval && parentKeymap != null && !actionIdToShortcuts.containsKey(actionId))
  if (!shouldRecord) {
    return
  }
  val preTake = getPreTakeShortcuts(actionId, actionIdToShortcuts, actionBinding, preTakeOverrides)
  if (shortcut in preTake) {
    preTakeOverrides.put(actionId, java.util.List.copyOf(preTake - shortcut))
  }
}

private fun KeymapImpl.recordPreTakeAllShortcutsRemoved(
  actionId: String,
  actionIdToShortcuts: Map<String, List<Shortcut>>,
  actionBinding: (String) -> String?,
  preTakeOverrides: MutableMap<String, List<Shortcut>?>,
  recordInheritedRemoval: Boolean,
) {
  if (preTakeOverrides.containsKey(actionId)) {
    preTakeOverrides.put(actionId, java.util.List.of())
  }
  else if (recordInheritedRemoval && parentKeymap != null && !actionIdToShortcuts.containsKey(actionId)) {
    val preTake = getPreTakeShortcuts(actionId, actionIdToShortcuts, actionBinding, preTakeOverrides)
    if (preTake.isNotEmpty()) {
      preTakeOverrides.put(actionId, java.util.List.of())
    }
  }
}

/**
 * Rebuilds the own entry of each action of [actionIds] as the keymap XML entry plus [remainingOperations] of the action.
 * The unload of a plugin uses it, because an operation cannot be undone from the current entry.
 * A runtime change of such an action is lost. A runtime change of any other action stays.
 */
private fun KeymapImpl.reconstructActions(
  actionIds: Set<String>,
  remainingOperations: List<KeymapShortcutOperation>,
  actionIdToShortcuts: MutableMap<String, List<Shortcut>>,
  actionBinding: (String) -> String?,
  changedShortcuts: MutableList<String>,
  preTakeOverrides: MutableMap<String, List<Shortcut>?>,
) {
  if (actionIds.isEmpty()) {
    return
  }

  val xmlEntries = HashMap<String, List<Shortcut>>()
  bundledDataHolder?.let {
    readActionEntries(keymapElement = it.read(), actionIdToShortcuts = xmlEntries, actionIds = null, onlyActionIds = actionIds)
    addImplicitShortcuts(actionIdToShortcuts = xmlEntries, actionBinding = actionBinding)
  }
  for (actionId in actionIds) {
    val xmlEntry = xmlEntries.get(actionId)
    if (xmlEntry == null) {
      actionIdToShortcuts.remove(actionId)
    }
    else {
      actionIdToShortcuts.put(actionId, xmlEntry)
    }
    preTakeOverrides.remove(actionId)
  }

  val operations = remainingOperations.filter { it.baseActionId?.let(actionIds::contains) == true }
  applyBaseOperations(operations = operations,
                      actionIdToShortcuts = actionIdToShortcuts,
                      actionBinding = actionBinding,
                      changedShortcuts = changedShortcuts,
                      preTakeOverrides = preTakeOverrides)
  changedShortcuts.addAll(actionIds)
}

private fun KeymapImpl.applyTakeShortcutOperations(
  actionIdToShortcuts: MutableMap<String, List<Shortcut>>,
  actionBinding: (String) -> String?,
  operationsProvider: (String) -> List<KeymapShortcutOperation>,
  changedShortcuts: MutableList<String>,
  preTakeOverrides: MutableMap<String, List<Shortcut>?>,
) {
  val chain = collectKeymapChain()
  var takesByPreviousAction: MutableMap<String, MutableList<Pair<String, Shortcut>>>? = null
  for (sourceIndex in chain.indices) {
    val sourceOperations = operationsProvider(chain.get(sourceIndex).name)
    for (operation in sourceOperations) {
      if (operation !is TakeShortcutOperation) {
        continue
      }
      var convertedShortcut = operation.shortcut
      for (j in (sourceIndex + 1) until chain.size) {
        convertedShortcut = chain.get(j).convertShortcutInternal(convertedShortcut)
      }
      if (takesByPreviousAction == null) {
        takesByPreviousAction = LinkedHashMap()
      }
      takesByPreviousAction
        .computeIfAbsent(operation.previousActionId) { ArrayList(2) }
        .add(operation.actionId to convertedShortcut)
    }
  }

  val affectedActionIds: Set<String> = when {
    takesByPreviousAction == null && preTakeOverrides.isEmpty() -> {
      preTakeOwnShortcuts = null
      return
    }
    takesByPreviousAction == null -> LinkedHashSet(preTakeOverrides.keys)
    preTakeOverrides.isEmpty() -> takesByPreviousAction.keys
    else -> LinkedHashSet<String>(takesByPreviousAction.size + preTakeOverrides.size).apply {
      addAll(takesByPreviousAction.keys)
      addAll(preTakeOverrides.keys)
    }
  }

  for (previousActionId in affectedActionIds) {
    val hadPreTakeOverride = preTakeOverrides.containsKey(previousActionId)
    val preTakeOwn = if (hadPreTakeOverride) preTakeOverrides.get(previousActionId) else actionIdToShortcuts.get(previousActionId)
    val preTakeEffective = getPreTakeShortcuts(previousActionId, actionIdToShortcuts, actionBinding, preTakeOverrides)
    val desired = ArrayList(preTakeEffective)
    val takes = takesByPreviousAction?.get(previousActionId)
    if (takes != null) {
      for ((ownerActionId, shortcut) in takes) {
        val ownerShortcuts = getPreTakeShortcuts(ownerActionId, actionIdToShortcuts, actionBinding, preTakeOverrides)
        if (shortcut in ownerShortcuts) {
          desired.remove(shortcut)
        }
      }
    }

    val currentEffective = getShortcutList(previousActionId, actionIdToShortcuts, actionBinding)
    if (!areShortcutsEqual(desired, currentEffective)) {
      if (!hadPreTakeOverride) {
        preTakeOverrides.put(previousActionId, preTakeOwn)
      }
      if (parentKeymap == null) {
        if (desired.isEmpty()) {
          actionIdToShortcuts.remove(previousActionId)
        }
        else {
          actionIdToShortcuts.put(previousActionId, java.util.List.copyOf(desired))
        }
      }
      else if (areShortcutsEqualToParent(desired, previousActionId, actionBinding)) {
        actionIdToShortcuts.remove(previousActionId)
      }
      else {
        actionIdToShortcuts.put(previousActionId, java.util.List.copyOf(desired))
      }
      changedShortcuts.add(previousActionId)
    }
    else if (!hadPreTakeOverride && preTakeOwn != null && !areShortcutsEqual(desired, preTakeEffective)) {
      preTakeOverrides.put(previousActionId, preTakeOwn)
    }

    if (hadPreTakeOverride && areShortcutsEqual(desired, preTakeEffective)) {
      val currentOwn = actionIdToShortcuts.get(previousActionId)
      if ((currentOwn == null && preTakeOwn == null) ||
          (currentOwn != null && preTakeOwn != null && areShortcutsEqual(currentOwn, preTakeOwn))) {
        preTakeOverrides.remove(previousActionId)
      }
    }
  }
  preTakeOwnShortcuts = if (preTakeOverrides.isEmpty()) null else preTakeOverrides
}

private fun KeymapImpl.getPreTakeShortcuts(
  actionId: String,
  actionIdToShortcuts: Map<String, List<Shortcut>>,
  actionBinding: (String) -> String?,
  localPreTake: Map<String, List<Shortcut>?>? = preTakeOwnShortcuts,
): List<Shortcut> {
  if (localPreTake != null && localPreTake.containsKey(actionId)) {
    localPreTake.get(actionId)?.let { return it }
  }
  else {
    actionIdToShortcuts.get(actionId)?.let { return it }
  }
  actionBinding(actionId)?.let { boundId ->
    return getPreTakeShortcuts(boundId, actionIdToShortcuts, actionBinding, localPreTake)
  }
  val parent = parentKeymap ?: return java.util.List.of()
  return parent.getPreTakeShortcuts(actionId, parent.actionIdToShortcuts.value, actionBinding)
    .map(::convertShortcutInternal)
}

private fun KeymapImpl.collectKeymapChain(): List<KeymapImpl> {
  if (parentKeymap == null) {
    return java.util.List.of(this)
  }
  val chain = ArrayList<KeymapImpl>(4)
  var current: KeymapImpl? = this
  while (current != null && chain.size < 100) {
    chain.add(current)
    current = current.parentKeymap
  }
  chain.reverse()
  return chain
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

// @spec ../../../../../../spec/settings-writes.spec.md

import org.jetbrains.annotations.ApiStatus.Experimental

/**
 * Collects a composable, **atomic** batch of settings writes. Get it from [SettingsContext.mutate], collect the
 * entries fluently, then call [apply] once:
 *
 * ```
 * projectCtx.mutate()
 *   .set(currentProfile, "release", context = appCtx)                  // an app-level discriminator
 *   .set(inspectionEnabled, false, projectCtx.access { this[currentProfile] = "release" })  // the pinned slot
 *   .copySlot(profileData, from = "default", to = "release")
 *   .apply()
 * ```
 *
 * **Fluent, not a lambda.** An entry is added only through these methods. So the operator `key[ctx] = v` cannot
 * appear "inside" a batch and silently run as a separate mutation. The cost is the explicit [apply] terminal.
 * Without it, nothing is written.
 *
 * **Semantics.**
 * - **Per-entry context.** Each entry defaults to the **current context** of the builder. At first it is the context
 *   that [SettingsContext.mutate] was called on, and [context] switches it for the entries that follow. An entry may
 *   also pass its own `context`, also an [access]-pinned one, for that entry only. So one batch can span the
 *   application, a project and a file.
 * - **In order.** The entries apply in the order added, and each one sees the effect of the earlier ones. A slotted
 *   entry uses the slots that its own context pins (see [accessFor]). An earlier entry that moves a discriminator
 *   does not change where it lands. One exception: the checks of a [set] and a [setIfUnset] entry compare with the
 *   values before the batch. An entry that must be stored after a slot operation or after another
 *   write of the same key uses [store].
 * - **Atomic.** [apply] validates and resolves every entry first, so a rejected entry fails the whole batch before
 *   anything is written. Then it applies them all under one lock, and no other writer interleaves. A read takes no
 *   lock, and it sees the model before the batch or after it, never a part of it (ADR 0136).
 *
 * Build and apply an instance once. It is not meant for reuse.
 */
@Experimental
interface SettingsMutationBuilder {
  /** Switches the current context for the entries that follow, until the next switch. The entries already added keep their context. */
  fun context(context: SettingsContext): SettingsMutationBuilder

  /**
   * Adds a write of [value] for [key] at [context]. A slotted [key] needs its slots pinned on that context. See
   * [SettingsKey.set].
   *
   * The entry stores [value] only when [key] reads another value at [context]. It removes the stored value of its
   * target layer instead, when [key] reads [value] without it. The checks compare with the values before the batch,
   * not with the entries added before it. Use [store] to store [value] in any case (ADR 00OKD4).
   *
   * @param context the context of the entry, or `null` for the current context
   */
  fun <T> set(key: SettingsKey<T>, value: T, context: SettingsContext? = null): SettingsMutationBuilder

  /**
   * Adds a write of [value] for [key] at [context] as [set] does, also when [key] already reads [value]. It never
   * removes a stored value. See [SettingsKey.store].
   *
   * @param context the context of the entry, or `null` for the current context
   */
  fun <T> store(key: SettingsKey<T>, value: T, context: SettingsContext? = null): SettingsMutationBuilder

  /**
   * Adds a write of [value] for [key] at [context] that stores [value] only into an unset key. The key is unset when
   * no layer that [key] reads at [context] stores a value of it. A stored value that does not parse is a stored value
   * too. As for [set], the entry stores [value] only when [key] reads another value, so it stores no default.
   *
   * Use it in a migration, which can run again. A repeated run then keeps a value that the user set after the first
   * run (ADR 00PYHB).
   *
   * @param context the context of the entry, or `null` for the current context
   */
  fun <T> setIfUnset(key: SettingsKey<T>, value: T, context: SettingsContext? = null): SettingsMutationBuilder

  /**
   * Adds a copy of the [from] slot of [mapKey] to [to] at [context]. See [SettingsMapKey.copySlot].
   *
   * @param context the context of the entry, or `null` for the current context
   */
  fun copySlot(mapKey: SettingsMapKey, from: String, to: String, context: SettingsContext? = null): SettingsMutationBuilder

  /**
   * Adds a drop of the [value] slot of [mapKey] at [context]. See [SettingsMapKey.dropSlot].
   *
   * @param context the context of the entry, or `null` for the current context
   */
  fun dropSlot(mapKey: SettingsMapKey, value: String, context: SettingsContext? = null): SettingsMutationBuilder

  /**
   * Adds a rename of the [from] slot of [mapKey] to [to] at [context]. See [SettingsMapKey.renameSlot].
   *
   * @param context the context of the entry, or `null` for the current context
   */
  fun renameSlot(mapKey: SettingsMapKey, from: String, to: String, context: SettingsContext? = null): SettingsMutationBuilder

  /**
   * Applies the whole batch atomically, and suspends until it is applied. A rejected entry throws the exception that
   * [SettingsKey.set] names for it, and then nothing in the batch is written.
   */
  suspend fun apply()

  /**
   * Queues the whole batch for an atomic apply, and returns at once. Use it where the caller can neither suspend nor
   * block, such as on the EDT. The vault applies the queued writes one by one, in the order of the calls
   * (ADR 00O7S2).
   *
   * A rejected entry is logged, and then nothing in the batch is written. The writes queued after it still apply. A
   * read right after the call can return the old value. Follow the keys through a [SettingsChangeListener] to see
   * the new values. [SettingsVault.flush] waits for the writes queued before it.
   */
  fun applyAsync()
}

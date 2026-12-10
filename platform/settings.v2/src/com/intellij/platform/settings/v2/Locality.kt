// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

// @spec ../../../../../../spec/layer-locality.spec.md

import org.jetbrains.annotations.ApiStatus.Experimental

/**
 * Tells the storage locality of one layer: which of two boundaries its values may cross. The first is the VCS
 * boundary: committed and shared, or kept out of the repository. The second is the machine boundary: the value may
 * cross the remote-development split between the frontend and the backend, or it stays where it is stored. The three
 * levels form a scale of reach.
 *
 * A layer has exactly **one** locality. Within one context, the layers resolve by
 * **[TEAM] < [LOCAL] < [ENVIRONMENTAL]** (see [byResolutionPrecedence]). The provider order only breaks a tie within
 * one locality. A key reads either only the [ENVIRONMENTAL] layers or only the [TEAM] and [LOCAL] layers (see
 * [KeyLocality]). So for one key, the order only means that the local value wins over the team value. An
 * environmental value never overrides a team or a local value. In the team-editing mode ([EDIT_TEAM_LAYER]) a
 * [KeyLocality.SHAREABLE] or a [KeyLocality.TEAM_WRITTEN] key reads no [LOCAL] layer at all.
 *
 * @see KeyLocality for the key-side policy that decides which localities a key may live in.
 */
@Experimental
enum class LayerLocality {
  /** Committed to VCS and shared across machines. It holds the shared team default. */
  TEAM,

  /**
   * Holds a personal value, which wins over the [TEAM] value. It is kept out of VCS for one user, but it still crosses
   * the remote-development split between the frontend and the backend. A value that must never go to VCS belongs in
   * [ENVIRONMENTAL], not here.
   */
  LOCAL,

  /**
   * Stays where it is stored: on one machine, or in one checkout. It never goes to VCS, to Settings Sync or to the other
   * remote-development side. Examples are an absolute tool path and a choice for one checkout. The name has nothing
   * to do with environment variables.
   */
  ENVIRONMENTAL,
  ;

  @Experimental
  companion object {
    /**
     * Holds the localities from the highest to the lowest resolution precedence: `ENVIRONMENTAL`, `LOCAL`, `TEAM`. A
     * read folds the layers of one context in this order, and a more specific locality overrides a wider one. The read
     * skips the localities that its key does not accept. So between localities, only `LOCAL` over `TEAM` can decide a
     * value. The order lives here, not in the declaration order of the enum.
     */
    val byResolutionPrecedence: List<LayerLocality> = listOf(ENVIRONMENTAL, LOCAL, TEAM)
  }
}

/**
 * Tells the locality policy of a key: which [LayerLocality] layers it may live in, and where a write lands by
 * default. A layer *is* a locality, and a key *constrains* which localities it accepts. So the two are separate
 * types, and the compatibility relation lives here.
 *
 * The relation makes an illegal combination impossible to declare. There is no "team-or-environmental" key, because
 * [ENVIRONMENTAL] is exclusive on both sides: a machine-bound path can only live in the environmental layer.
 *
 * To pick the policy of a new key, ask whether the team may share the value:
 * - Yes, and each user may override it: use [SHAREABLE]. An example is a code style option.
 * - Yes, and the value belongs to the project itself: use [TEAM_WRITTEN]. A change of the value must reach the team.
 *   A user can still override it by hand in the local file. An example is the module data of a directory.
 * - No, it belongs to one machine or one checkout: use [ENVIRONMENTAL]. Examples are a tool path and the
 *   technologies enabled in one checkout.
 *
 * A value that must never go to VCS needs [ENVIRONMENTAL]. A [SHAREABLE] value can land in the team layer, for
 * example in the team-editing mode ([EDIT_TEAM_LAYER]).
 */
@Experimental
enum class KeyLocality(
  private val readableFrom: Set<LayerLocality>,
  private val writableTo: Set<LayerLocality> = readableFrom,
) {
  /** Team or local: the ordinary key. A write defaults to [LayerLocality.LOCAL]. A write to the team layer is an explicit action. */
  SHAREABLE(setOf(LayerLocality.TEAM, LayerLocality.LOCAL)),

  /**
   * Team or local for a read, team only for a write. A read is the read of a [SHAREABLE] key: the local value wins
   * over the team value. A write lands only in a [LayerLocality.TEAM] layer. So a local value comes only from a user
   * who writes the local file by hand (ADR 0159O3).
   */
  TEAM_WRITTEN(setOf(LayerLocality.TEAM, LayerLocality.LOCAL), writableTo = setOf(LayerLocality.TEAM)),

  /**
   * Environmental only: a value of one machine or one checkout, such as a path. A read and a write never touch the
   * team or local layers.
   */
  ENVIRONMENTAL(setOf(LayerLocality.ENVIRONMENTAL)),
  ;

  /** Returns whether a key with this policy may resolve from a layer of the [layer] locality. */
  fun accepts(layer: LayerLocality): Boolean = layer in readableFrom

  /**
   * Lists the localities a write tries at each context, most-preferred first: the writable ones, in the order of
   * [LayerLocality.byResolutionPrecedence]. The context is the outer axis: a write tries every locality at one
   * context before it moves to a wider one. So a `SHAREABLE` write lands in a `TEAM` layer at a narrower context
   * before a `LOCAL` layer at a wider one.
   */
  val writePreference: List<LayerLocality> = LayerLocality.byResolutionPrecedence.filter { it in writableTo }
}

/**
 * Holds the per-machine **team-editing mode** (ADR 0076, ADR 00OB5G). While it is `true` at a context, a
 * [KeyLocality.SHAREABLE] or a [KeyLocality.TEAM_WRITTEN] key uses no [LayerLocality.LOCAL] layer at that context.
 * A read, a write and a slot
 * operation skip each local layer, and a write lands only in a [LayerLocality.TEAM] layer. The local layers stay in
 * their files. So a user turns the mode on once, then sees and edits the shared team settings directly.
 *
 * A read takes the mode that its read context resolves, and it skips the local layers of every context of its chain.
 * The key is itself [KeyLocality.ENVIRONMENTAL], so the mode is bound to the machine and is never committed or
 * shared. Only a project context or a wider one accepts this key. An environmental key does not depend on the mode.
 */
@Experimental
val EDIT_TEAM_LAYER: SettingsKey<Boolean> = SettingsKey(
  name = "settings.editTeamLayer",
  default = false,
  locality = KeyLocality.ENVIRONMENTAL,
  contextFilter = SettingsContextFilters.PROJECT_OR_WIDER,
)

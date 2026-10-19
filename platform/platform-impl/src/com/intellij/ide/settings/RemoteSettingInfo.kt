// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.settings

/**
 * Information about how some setting should be synchronized between backend and frontend.
 *
 * Declare the settings component as `applicationSettings` or `projectSettings` in the XML.
 * A per-client service (`client="all"`) and `@State(perClient = true)` are deprecated for a settings component.
 */
class RemoteSettingInfo(
  val direction: Direction,
  /**
   * Deprecated. CodeWithMe is not supported since 2026.2, so a guest never connects.
   * Keep the default `false`. A `true` value requires the deprecated `@State(perClient = true)`.
   */
  @Deprecated("CodeWithMe is not supported since 2026.2, so this property doesn't make sense anymore")
  val allowedInCwm: Boolean = false
) {
  enum class Direction(
    /**
     * Sending endpoint (for all events or only for initial events)
     */
    val from: Endpoint,
    /**
     * Receiving endpoint (for all events or only for initial events)
     */
    val to: Endpoint,
    /**
     * * `true` if all events are sent only from [from] to [to]
     * * `false` if events are sent both ways, except from initial changes; they are sent only from [from] to [to]
     */
    val isOneDirectionOnly: Boolean
  ) {
    /**
     * Sync only changes from the backend to the frontend
     */
    OnlyFromBackend(from = Endpoint.Backend, to = Endpoint.Frontend, isOneDirectionOnly = true),

    /**
     * Sync only changes from the frontend to the backend
     */
    OnlyFromFrontend(from = Endpoint.Frontend, to = Endpoint.Backend, isOneDirectionOnly = true),

    /**
     * Sync both ways, but take the initial value from the backend
     */
    InitialFromBackend(from = Endpoint.Backend, to = Endpoint.Frontend, isOneDirectionOnly = false),

    /**
     * Sync both ways, but take the initial value from the frontend
     */
    InitialFromFrontend(from = Endpoint.Frontend, to = Endpoint.Backend, isOneDirectionOnly = false),

    /**
     * Do not synchronize at all
     */
    DoNotSynchronize(from = Endpoint.None, to = Endpoint.None, isOneDirectionOnly = /* doesn't mean anything here */ true)
  }

  enum class Endpoint {
    Backend,
    Frontend,
    None
  }
}
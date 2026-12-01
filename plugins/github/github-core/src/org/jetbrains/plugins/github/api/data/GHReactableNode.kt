// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.api.data

class GHReactableNode(
  id: String,
  override val reactions: GHReactable.ReactionConnection,
) : GHNode(id), GHReactable

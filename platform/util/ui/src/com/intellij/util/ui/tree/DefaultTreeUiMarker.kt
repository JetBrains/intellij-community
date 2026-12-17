// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.ui.tree

import org.jetbrains.annotations.ApiStatus

/**
 * Marks `com.intellij.ui.tree.ui.DefaultTreeUI` and each subclass of it.
 * A module that cannot name that class checks the tree UI against this interface.
 */
@ApiStatus.Internal
interface DefaultTreeUiMarker

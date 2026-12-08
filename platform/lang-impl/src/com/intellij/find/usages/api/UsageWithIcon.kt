// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.find.usages.api

import org.jetbrains.annotations.ApiStatus
import javax.swing.Icon

/**
 * Marks a usage that supplies the icon of its row in the usage view.
 * Implement this when the usage element gives no meaningful icon, for example in a file with flat PSI.
 */
@ApiStatus.Experimental
interface UsageWithIcon {
  val icon: Icon?
}

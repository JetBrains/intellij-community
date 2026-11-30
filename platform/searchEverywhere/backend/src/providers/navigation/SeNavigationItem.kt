// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.searchEverywhere.backend.providers.navigation

import com.intellij.navigation.NavigationItem
import com.intellij.platform.searchEverywhere.SeExtendedInfo
import com.intellij.platform.searchEverywhere.SeItem
import com.intellij.platform.searchEverywhere.presentations.SeItemPresentation
import com.intellij.platform.searchEverywhere.presentations.SeTargetItemPresentationBuilder
import org.jetbrains.annotations.ApiStatus.Internal

/**
 * A search result that is a [NavigationItem]. The presentation comes from [NavigationItem.getPresentation].
 */
@Internal
class SeNavigationItem(
  override val rawObject: NavigationItem,
  private val weight: Int,
  val extendedInfo: SeExtendedInfo?,
  val isMultiSelectionSupported: Boolean,
) : SeItem {
  override fun weight(): Int = weight
  override suspend fun presentation(): SeItemPresentation = SeTargetItemPresentationBuilder()
    .withIcon(rawObject.presentation?.getIcon(false))
    .withPresentableText(rawObject.presentation?.presentableText ?: "")
    .withContainerText(rawObject.presentation?.locationString)
    .withExtendedInfo(extendedInfo)
    .withMultiSelectionSupported(isMultiSelectionSupported)
    .build()
}

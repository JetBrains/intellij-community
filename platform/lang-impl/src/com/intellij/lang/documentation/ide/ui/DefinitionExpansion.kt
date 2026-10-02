// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.documentation.ide.ui

import com.intellij.lang.documentation.ide.impl.DocumentationUsageCollector

internal data class DefinitionExpansion(
  private val detailsExpanded: Boolean = false,
  private val annotationsExpanded: Boolean = false,
) {
  fun showsDetails(): Boolean = detailsExpanded

  fun showsAllAnnotations(): Boolean = annotationsExpanded

  fun withDetailsToggled(): DefinitionExpansion = copy(detailsExpanded = !detailsExpanded)

  fun withAnnotationsToggled(): DefinitionExpansion = copy(annotationsExpanded = !annotationsExpanded)

  fun logDetailsExpanded() {
    DocumentationUsageCollector.EXPANDABLE_DEFINITION_EXPANDED.log(detailsExpanded)
  }
}

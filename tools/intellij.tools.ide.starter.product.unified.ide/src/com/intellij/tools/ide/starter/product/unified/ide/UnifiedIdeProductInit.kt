// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.ide.starter.product.unified.ide

import com.intellij.ide.starter.di.di
import com.intellij.ide.starter.models.IdeInfo
import com.intellij.ide.starter.models.IdeInfoType
import com.intellij.ide.starter.models.IdeProductInit
import org.kodein.di.direct
import org.kodein.di.instance

/**
 * JetBrains Focus [IdeInfo] resolved from DI.
 *
 * JetBrains Focus is the standalone light IDE. It opens a directory as a light project, with no project import and no indexing.
 * Tests that need JetBrains Focus should depend on this module `intellij.tools.ide.starter.product.unified.ide`.
 */
val IdeInfo.Companion.UnifiedIde: IdeInfo
  get() {
    return di.direct.instance<IdeInfo>(tag = IdeInfoType.UNIFIED_IDE)
  }

/**
 * The platform prefix is the `UnifiedIde` key of `build/dev-build.json`; the executable name is the `script` name of its application info.
 *
 * JetBrains Focus does not bundle the performance-testing plugin, which carries the driver and the command runner of the starter.
 * A dev build therefore adds it as an additional module, the way the Gateway dev build does.
 */
internal val DefaultUnifiedIde = IdeInfo(
  productCode = "JB",
  platformPrefix = "UnifiedIde",
  executableFileName = "jetbrains",
  fullName = "JetBrains Focus",
  additionalModules = listOf("intellij.performanceTesting"),
)

/**
 * Registers JetBrains Focus [IdeInfo] in DI.
 */
class UnifiedIdeProductInit : IdeProductInit {
  override val ideInfoType: IdeInfoType = IdeInfoType.UNIFIED_IDE
  override val ideInfo: IdeInfo = DefaultUnifiedIde
}

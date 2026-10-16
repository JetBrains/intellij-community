// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editor.testFramework

import com.intellij.openapi.util.IconLoader
import com.intellij.platform.icons.impl.intellij.IntelliJIconManager
import com.intellij.ui.IconManager
import com.intellij.ui.icons.CoreIconManager
import org.junit.jupiter.api.extension.AfterAllCallback
import org.junit.jupiter.api.extension.BeforeAllCallback
import org.junit.jupiter.api.extension.ExtensionContext

/**
 * Activates the icons of the IDE for a test class: [IconManager] with [CoreIconManager], [IconLoader], and the new icons API
 * with [IntelliJIconManager]. Only the IDE startup activates them, and only when it is not headless.
 *
 * After the class, the extension deactivates only what it activated. So a class keeps the icons that an earlier class or
 * extension activated. [IconLoader] has no state that a test can read. The IDE startup activates it together with
 * [IconManager], so the extension treats the two as one pair: it deactivates [IconLoader] only if it activated
 * [IconManager]. The new icons API has no deactivation, so it stays active.
 *
 * JUnit uses the same extension instance for a `@Nested` class. So the extension counts the [activate] calls, and only the
 * last [restore] call deactivates the icons.
 */
class ActivateIconsExtension : BeforeAllCallback, AfterAllCallback {
  private var depth = 0
  private var activated = false

  override fun beforeAll(context: ExtensionContext): Unit = activate()

  override fun afterAll(context: ExtensionContext): Unit = restore()

  fun activate() {
    if (depth++ > 0) return
    // `IconManager.activate` does nothing when the manager is active, so only a changed class tells that this call activated it
    val managerClass = IconManager.getInstance().javaClass
    IconManager.activate(CoreIconManager())
    activated = IconManager.getInstance().javaClass != managerClass
    IntelliJIconManager.activate()
    IconLoader.activate()
  }

  fun restore() {
    if (--depth > 0 || !activated) return
    IconLoader.deactivate()
    IconManager.deactivate()
    activated = false
  }
}

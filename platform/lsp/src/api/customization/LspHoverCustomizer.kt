// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api.customization

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.eclipse.lsp4j.Location

sealed class LspHoverCustomizer

open class LspHoverSupport : LspHoverCustomizer() {
  /**
   * Whether the IDE asks the server for hover information in [file].
   * When false, Ctrl+hover doesn't ask the server either.
   */
  open fun shouldAskServerForHover(file: VirtualFile): Boolean = true

  /**
   * The location that [url] points to, or null when [url] has no location.
   * The [url] is a link in the hover of the server, which the user clicked.
   *
   * For a location, the IDE shows the hover of the server at the start of the location.
   * The user can navigate from that hover to the location.
   * For null, the IDE opens a web link (`http`, `https`, `mailto`, `ftp`) in the browser and ignores any other link.
   *
   * Override this function when the server writes the links in a format that only its own client knows,
   * for example, a `command:` link of VS Code.
   * The IDE calls this function under the read lock, so do not send a request to the server here.
   */
  @RequiresReadLock
  @RequiresBackgroundThread
  open fun resolveLinkLocation(url: String): Location? = null
}

object LspHoverDisabled : LspHoverCustomizer()

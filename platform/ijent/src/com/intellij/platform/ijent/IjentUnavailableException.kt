// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ijent

import com.intellij.openapi.diagnostic.Attachment
import com.intellij.platform.eel.EelUnavailableException
import org.jetbrains.annotations.Nls

/**
 * This error declares that communication with a specific IJent is impossible anymore.
 * To keep working with a remote machine, a new IJent should be launched.
 */
@Deprecated("Use EelUnavailableException instead")
class IjentUnavailableException(message: @Nls String) : EelUnavailableException.CommunicationFailure(message, null) {
  @Suppress("HardCodedStringLiteral")
  @Deprecated("Use EelUnavailableException instead")
  class ClosedByApplication(
    message: String,
    cause: Throwable?,
  ) : IntendedExit(message, cause)

  @Deprecated("Use EelUnavailableException instead")
  class CommunicationFailure(
    message: String,
    cause: Throwable?,
    private vararg val attachments: Attachment,
  ) : EelUnavailableException.CommunicationFailure(message, cause)
}
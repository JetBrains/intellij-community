// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.bridge.actionSystem

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.progress.ProcessCanceledException
import org.jetbrains.jewel.bridge.ComposeSemanticsTreeUtils
import org.jetbrains.jewel.foundation.InternalJewelApi
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

@OptIn(InternalJewelApi::class)
public class ComposePasteProviderTest {
    @Test
    public fun `paste provider updates on EDT`() {
        assertSame(ActionUpdateThread.EDT, ComposePasteProvider().actionUpdateThread)
    }

    @Test
    public fun `focused component lookup returns null when semantics traversal fails`() {
        assertNull(
            ComposeSemanticsTreeUtils.findFocusedComponent {
                throw NullPointerException("transient Compose semantics tree mutation")
            }
        )
    }

    @Test
    public fun `focused component lookup does not swallow cancellation`() {
        assertThrows<ProcessCanceledException> {
            ComposeSemanticsTreeUtils.findFocusedComponent { throw ProcessCanceledException() }
        }
    }
}

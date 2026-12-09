// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.fir.uast.test

import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.project.Project
import org.jetbrains.kotlin.analysis.api.KaPlatformInterface
import org.jetbrains.kotlin.analysis.api.platform.modification.publishGlobalModuleStateModificationEvent

@OptIn(KaPlatformInterface::class)
fun Project.invalidateAllCachesForUastTests() {
    runWriteActionAndWait {
        publishGlobalModuleStateModificationEvent()
    }
}

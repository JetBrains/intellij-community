// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.statistics.compilationError

import org.jetbrains.kotlin.fir.analysis.diagnostics.FirErrors
import org.jetbrains.kotlin.fir.analysis.diagnostics.js.FirJsErrors
import org.jetbrains.kotlin.fir.analysis.diagnostics.jvm.FirJvmErrors
import org.jetbrains.kotlin.fir.analysis.diagnostics.native.FirNativeErrors
import org.jetbrains.kotlin.fir.analysis.diagnostics.wasm.FirWasmErrors
import org.jetbrains.kotlin.fir.analysis.diagnostics.web.common.FirWebCommonErrors
import org.jetbrains.kotlin.fir.builder.FirSyntaxErrors

private val kotlinFirDiagnosticIds = buildSet {
    for (container in listOf(FirErrors, FirJsErrors, FirJvmErrors, FirNativeErrors, FirSyntaxErrors, FirWasmErrors, FirWebCommonErrors)) {
        container.getRendererFactory().MAP.factories.mapTo(this) { it.name }
    }
}

fun isKotlinFirDiagnosticId(id: String): Boolean = id.uppercase() in kotlinFirDiagnosticIds

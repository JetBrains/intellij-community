// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.statistics.compilationError

import com.intellij.internal.statistic.eventLog.validator.ValidationResultType
import com.intellij.internal.statistic.eventLog.validator.rules.EventContext
import com.intellij.internal.statistic.eventLog.validator.rules.impl.CustomValidationRule

class KotlinCompilationErrorIdValidationRule : CustomValidationRule() {
    override fun getRuleId(): String = "kotlin.compilation.error.id"

    override fun doValidate(data: String, context: EventContext): ValidationResultType {
        return if (isKotlinFirDiagnosticId(data))
            ValidationResultType.ACCEPTED
        else
            ValidationResultType.REJECTED
    }
}

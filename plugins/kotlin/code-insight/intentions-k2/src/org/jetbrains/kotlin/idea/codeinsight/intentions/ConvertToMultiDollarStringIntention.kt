// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.codeinsight.intentions

import org.jetbrains.kotlin.idea.codeinsights.impl.base.quickFix.ConvertToMultiDollarStringFix

/**
 * The intention is [ConvertToMultiDollarStringFix], as the fix of `CanConvertToMultiDollarStringInspection`,
 * so the editor shows one item for both.
 */
internal class ConvertToMultiDollarStringIntention : ConvertToMultiDollarStringFix()

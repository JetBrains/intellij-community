// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.parameterInfo

/**
 * Runs the parameter info tests of [AbstractFirParameterInfoTest] with the multiline parameter info.
 */
abstract class AbstractFirMultilineParameterInfoTest : AbstractFirParameterInfoTest(isMultiline = true)

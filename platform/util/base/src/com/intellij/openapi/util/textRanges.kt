// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.util

/**
 * Returns the [TextRange] of the offsets of this range.
 * The end of an [IntRange] is inclusive, and the end of a [TextRange] is exclusive. An empty range gives an empty [TextRange] at [IntRange.first].
 * Use it, for example, for the range of a [MatchResult] or a [MatchGroup].
 */
fun IntRange.toTextRange(): TextRange = if (isEmpty()) TextRange(first, first) else TextRange(first, last + 1)

/**
 * Returns the [IntRange] of the offsets of this range.
 * The end of a [TextRange] is exclusive, and the end of an [IntRange] is inclusive. An empty range gives an empty [IntRange].
 */
fun TextRange.toIntRange(): IntRange = startOffset until endOffset

// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

@file:JvmName("StringUtils")

package org.jetbrains.kotlin.idea.base.util

import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
fun String.collapseSpaces(): String {
    val builder = StringBuilder()
    var haveSpaces = false
    for (c in this) {
        if (c.isWhitespace()) {
            haveSpaces = true
        } else {
            if (haveSpaces) {
                builder.append(" ")
                haveSpaces = false
            }
            builder.append(c)
        }
    }
    return builder.toString()
}

@ApiStatus.Internal
fun String.substringBeforeLastOrNull(delimiter: String): String? {
    val index = lastIndexOf(delimiter)
    return if (index == -1) null else substring(0, index)
}

@ApiStatus.Internal
fun String.substringAfterLastOrNull(delimiter: String): String? {
    val index = lastIndexOf(delimiter)
    return if (index == -1) null else substring(index + 1, length)
}

/**
 * Returns this string with the first character in upper case when that character is an ASCII letter.
 * Any other first character stays as it is.
 */
@ApiStatus.Internal
fun String.capitalizeAsciiOnly(): String {
    if (isEmpty()) return this
    val first = this[0]
    return if (first in 'a'..'z') first.uppercaseChar() + substring(1) else this
}

/**
 * Returns this string with the first character in lower case when that character is an ASCII letter.
 * Any other first character stays as it is.
 */
@ApiStatus.Internal
fun String.decapitalizeAsciiOnly(): String {
    if (isEmpty()) return this
    val first = this[0]
    return if (first in 'A'..'Z') first.lowercaseChar() + substring(1) else this
}

/**
 * Returns this string with each ASCII letter in lower case.
 * A non-ASCII character stays as it is, so the result does not depend on the Unicode case rules.
 */
@ApiStatus.Internal
fun String.toLowerCaseAsciiOnly(): String {
    val builder = StringBuilder(length)
    for (c in this) {
        builder.append(if (c in 'A'..'Z') c.lowercaseChar() else c)
    }
    return builder.toString()
}

/**
 * Returns this string with each ASCII letter in upper case.
 * A non-ASCII character stays as it is, so the result does not depend on the Unicode case rules.
 */
@ApiStatus.Internal
fun String.toUpperCaseAsciiOnly(): String {
    val builder = StringBuilder(length)
    for (c in this) {
        builder.append(if (c in 'a'..'z') c.uppercaseChar() else c)
    }
    return builder.toString()
}
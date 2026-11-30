// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions.searcheverywhere

import org.jetbrains.annotations.ApiStatus
import java.lang.Double.isFinite
import java.lang.Long.parseLong
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The result of the calculator of Search Everywhere. The ML ranking keys a calculator item by it.
 *
 * @param value The value of [expression], see [evaluate]
 * @param expression The query that the user typed, for example `2+2`
 */
@ApiStatus.Internal
data class EvaluationResult(val value: String, val expression: String)

/**
 * Evaluates [input] as an arithmetic expression, and formats the result. The calculator provider of Search Everywhere uses it.
 * An input that is no expression throws a [RuntimeException].
 */
@ApiStatus.Internal
fun evaluate(input: String): String {
  return format(round(doEvaluate(input)))
}

/**
 * Converted to Kotlin from Java code taken here: https://stackoverflow.com/a/26227947/1417609
 *
 * Grammar:
 * expression = term
 *            | expression `+` term
 *            | expression `-` term
 * term       = factor
 *            | term `*` factor
 *            | term `/` factor
 * factor     = `+` factor
 *            | `-` factor
 *            | primary
 * primary    = `(` expression `)`
 *            | number
 *            | functionName factor
 *            | factor `^` factor
 */
private fun doEvaluate(str: String): Double {
  return object : Any() {
    var pos = -1
    var ch: Char = Char.MIN_VALUE

    fun nextChar() {
      ch = str.getOrElse(++pos) { Char.MIN_VALUE }
    }

    fun eat(charToEat: Char): Boolean {
      while (ch == ' ') {
        nextChar()
      }
      if (ch == charToEat) {
        nextChar()
        return true
      }
      return false
    }

    fun parseExpression(): Double {
      var x = parseTerm()
      while (true) {
        when {
          eat('+') -> x += parseTerm() // addition
          eat('-') -> x -= parseTerm() // subtraction
          else -> return x
        }
      }
    }

    fun parseTerm(): Double {
      var x = parseFactor()
      while (true) {
        when {
          eat('*') -> x *= parseFactor() // multiplication
          eat('/') -> x /= parseFactor() // division
          else -> return x
        }
      }
    }

    fun parseFactor(): Double {
      return when {
        eat('+') -> parseFactor() // unary plus
        eat('-') -> -parseFactor() // unary minus
        else -> parsePrimary()
      }
    }

    fun parsePrimary(): Double {
      var x: Double
      if (eat('(')) { // parentheses
        x = parseExpression()
        eat(')')
      }
      else if (eat('0')) {
        x = when {
          eat('x') || eat('X') -> parseHex()
          eat('b') || eat('B') -> parseBinary()
          else -> parseDecimalOrOctal()
        }
      }
      else {
        val startPos = pos
        when (ch) {
          in '1'..'9', '.' -> { // numbers
            nextChar()
            while (ch in '0'..'9' || ch == '.') {
              nextChar()
            }
            x = str.substring(startPos, pos).toDouble()
          }
          in 'a'..'z' -> { // functions
            while (ch in 'a'..'z') {
              nextChar()
            }
            val func = str.substring(startPos, pos)
            x = parseFactor()
            x = when (func) {
              "sqrt" -> sqrt(x)
              "sin" -> sin(Math.toRadians(x))
              "cos" -> cos(Math.toRadians(x))
              "tan" -> tan(Math.toRadians(x))
              else -> throw RuntimeException("Unknown function: $func")
            }
          }
          else -> {
            throw RuntimeException("Unexpected: $ch")
          }
        }
      }
      if (eat('^')) {
        x = x.pow(parseFactor()) // exponentiation
      }
      return x
    }

    private fun parseHex(): Double {
      val startPos = pos
      while (ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F') {
        nextChar()
      }
      return parseLong(str.substring(startPos, pos), 16).toDouble()
    }

    private fun parseBinary(): Double {
      val startPos = pos
      while (ch == '0' || ch == '1') {
        nextChar()
      }
      return parseLong(str.substring(startPos, pos), 2).toDouble()
    }

    private fun parseDecimalOrOctal(): Double {
      val startPos = pos
      if (eat('.')) {
        while (ch in '0'..'9' || ch == '.') {
          nextChar()
        }
        return str.substring(startPos, pos).toDouble()
      }
      else if (ch in '0'..'7') {
        while (ch in '0'..'7') {
          nextChar()
        }
        return parseLong(str.substring(startPos, pos), 8).toDouble()
      }
      else {
        return 0.0
      }
    }

    fun parse(): Double {
      nextChar()
      val x = parseExpression()
      if (pos < str.length) {
        throw RuntimeException("Unexpected: $ch")
      }
      return x
    }
  }.parse()
}

private const val precision: Int = 9

/**
 * `x.yyEzz` will have maximum [precision] digits after decimal separator in exponential notation
 */
private const val minExponentialNotationValue: Long = 1_000_000_000 // 10 ^ maxFractionDigits

private fun round(value: Double): Double {
  if (isFinite(value)) {
    return BigDecimal(value.toString()).setScale(precision, RoundingMode.HALF_UP).toDouble()
  }
  else {
    return value
  }
}

private fun format(doubleValue: Double): String {
  val longValue = doubleValue.toLong()
  val pattern = if (abs(longValue) < minExponentialNotationValue) "0" else "0E0"
  val df = DecimalFormat(pattern, DecimalFormatSymbols.getInstance(Locale.ENGLISH)).apply {
    maximumFractionDigits = precision
  }
  return if (longValue.toDouble() == doubleValue) {
    df.format(longValue)
  }
  else {
    df.format(doubleValue)
  }
}

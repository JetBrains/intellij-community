// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
interface I

open class Base<T>

class Derived<T> : Base<T>() {
    fun describe(t: T): String = "Derived($t)"
}

fun <T> base(t: T): Base<T> = Derived()

fun main() {
    val b = base(object : I {})
    <caret>val a = 1
}

// ELEMENT: describe
// RUNTIME_TYPE: Derived
// AUTOCOMPLETE_SETTING: true

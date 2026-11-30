// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
fun main() {
    val b: Base<String> = Derived<String, Int>()
    <caret>val a = 1
}

open class Base<T>

class Derived<T, U> : Base<T>() {
    fun describe(t: T): String = "Derived($t)"
}

// ELEMENT: describe
// RUNTIME_TYPE: Derived
// AUTOCOMPLETE_SETTING: true

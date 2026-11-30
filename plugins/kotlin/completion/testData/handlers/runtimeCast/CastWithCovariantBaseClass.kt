// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
fun main() {
    val b: Base<Any> = Derived<String>()
    <caret>val a = 1
}

open class Base<out T>

class Derived<T> : Base<T>() {
    fun describe(t: T): String = "Derived($t)"
}

// ELEMENT: describe
// RUNTIME_TYPE: Derived
// AUTOCOMPLETE_SETTING: true

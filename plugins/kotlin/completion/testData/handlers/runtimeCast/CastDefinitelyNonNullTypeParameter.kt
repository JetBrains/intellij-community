// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
fun main() {
    inBase(Derived<String>())
}

fun <T : Base<String>?> inBase(t: T & Any) {
    <caret>val a = 1
}

open class Base<T>

class Derived<T> : Base<T>() {
    fun funInDerived(t: T): String = "Derived.funInDerived($t)"
}

// ELEMENT: funInDerived
// RUNTIME_TYPE: Derived
// AUTOCOMPLETE_SETTING: true

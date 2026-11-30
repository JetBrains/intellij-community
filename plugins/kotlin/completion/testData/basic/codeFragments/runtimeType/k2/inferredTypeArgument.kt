// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
fun main(args: Array<String>) {
    val b: Base<String> = Derived()
    <caret>val a = 1
}

open class Base<T>

class Derived<T> : Base<T>() {
    fun describe(t: T, times: Int): String = "Derived($t x$times)"
}

// INVOCATION_COUNT: 1
// EXIST: { itemText: "describe", tailText: "(t: String, times: Int)", attributes: "grayed" }
// NOTHING_ELSE


// RUNTIME_TYPE: Derived

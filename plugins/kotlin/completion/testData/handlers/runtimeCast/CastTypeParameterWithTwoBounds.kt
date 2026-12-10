// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
fun main() {
    twoBounds(Both<String, Int>())
}

fun <T> twoBounds(t: T) where T : Base<String>, T : Pairish<Int, String> {
    <caret>val a = 1
}

open class Base<T>

interface Pairish<A, B>

class Both<X, Y> : Base<X>(), Pairish<Y, X> {
    fun both(x: X, y: Y): String = "Both(x=$x, y=$y)"
}

// ELEMENT: both
// RUNTIME_TYPE: Both
// AUTOCOMPLETE_SETTING: true

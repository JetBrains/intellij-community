// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
fun main() {
    val s: Two<String, Int> = Swap<Int, String>()
    <caret>val a = 1
}

open class Two<A, B>

class Swap<X, Y> : Two<Y, X>() {
    fun pick(x: X, y: Y): String = "Swap(x=$x, y=$y)"
}

// ELEMENT: pick
// RUNTIME_TYPE: Swap
// AUTOCOMPLETE_SETTING: true

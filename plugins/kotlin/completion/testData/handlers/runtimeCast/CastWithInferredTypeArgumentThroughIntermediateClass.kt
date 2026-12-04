// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
fun main() {
    val b: Base<String> = Leaf()
    <caret>val a = 1
}

open class Base<T>

open class Mid<M> : Base<M>()

class Leaf<L> : Mid<L>() {
    fun leaf(l: L): String = "Leaf($l)"
}

// ELEMENT: leaf
// RUNTIME_TYPE: Leaf
// AUTOCOMPLETE_SETTING: true

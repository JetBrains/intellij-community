// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
fun main() {
    val m = java.util.Collections.singletonMap("a", java.util.Collections.singletonList("b"))
    <caret>val a = 1
}

// ELEMENT: clone
// RUNTIME_TYPE: java.util.HashMap
// AUTOCOMPLETE_SETTING: true

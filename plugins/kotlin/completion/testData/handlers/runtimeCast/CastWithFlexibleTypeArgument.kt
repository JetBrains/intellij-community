// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
fun main() {
    val l = java.util.Collections.singletonList("a")
    <caret>val a = 1
}

// ELEMENT: ensureCapacity
// RUNTIME_TYPE: java.util.ArrayList
// AUTOCOMPLETE_SETTING: true

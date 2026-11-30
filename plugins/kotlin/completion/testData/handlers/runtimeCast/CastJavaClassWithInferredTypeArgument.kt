// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future

fun main() {
    val f: Future<String> = CompletableFuture()
    <caret>val a = 1
}

// ELEMENT: complete
// RUNTIME_TYPE: java.util.concurrent.CompletableFuture
// AUTOCOMPLETE_SETTING: true

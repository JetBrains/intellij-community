// SHOW_KOTLIN_VARIABLES

@file:OptIn(ExperimentalUnsignedTypes::class)

package frameInlineClassSuspendLocals

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

@JvmInline
value class IntHolder(val a: Int)

fun launch(block: suspend () -> Unit) {
    block.startCoroutine(Continuation(EmptyCoroutineContext) {})
}

suspend fun suspendPoint() {}

suspend fun test() {
    val u: UInt = 1u
    val ih = IntHolder(2)
    val bytes = ubyteArrayOf(255u)
    suspendPoint()
    //Breakpoint!
    println(u.toInt() + ih.a + bytes[0].toInt())
}

fun main() {
    launch { test() }
}

// PRINT_FRAME

// EXPRESSION: u.toInt() + ih.a
// RESULT: 3: I

// EXPRESSION: bytes[0].toInt()
// RESULT: 255: I

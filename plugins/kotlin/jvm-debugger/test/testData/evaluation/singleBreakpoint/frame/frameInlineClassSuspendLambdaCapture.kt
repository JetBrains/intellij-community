// SHOW_KOTLIN_VARIABLES

@file:OptIn(ExperimentalUnsignedTypes::class)

package frameInlineClassSuspendLambdaCapture

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

@JvmInline
value class InlineClass(val a: Int)

fun launch(block: suspend () -> Unit) {
    block.startCoroutine(Continuation(EmptyCoroutineContext) {})
}

fun InlineClass.test(ic: InlineClass, u: UInt, bytes: UByteArray) {
    launch {
        //Breakpoint!
        println(a + ic.a + u.toInt() + bytes[0].toInt())
    }
}

fun main() {
    InlineClass(3).test(InlineClass(1), 2u, ubyteArrayOf(255u))
}

// PRINT_FRAME

// EXPRESSION: ic.a
// RESULT: 1: I

// EXPRESSION: u.toInt()
// RESULT: 2: I

// EXPRESSION: a
// RESULT: 3: I

// EXPRESSION: bytes[0].toInt()
// RESULT: 255: I

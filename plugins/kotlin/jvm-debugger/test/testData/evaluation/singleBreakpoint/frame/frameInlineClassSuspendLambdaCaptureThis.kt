// SHOW_KOTLIN_VARIABLES

package frameInlineClassSuspendLambdaCaptureThis

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

fun launch(block: suspend () -> Unit) {
    block.startCoroutine(Continuation(EmptyCoroutineContext) {})
}

@JvmInline
value class InlineClass(val a: Int) {
    fun member(x: Int) {
        launch {
            //Breakpoint!
            println(a + x)
        }
    }
}

fun main() {
    InlineClass(1).member(2)
}

// PRINT_FRAME

// EXPRESSION: a
// RESULT: 1: I

// EXPRESSION: this
// RESULT: instance of frameInlineClassSuspendLambdaCaptureThis.InlineClass(id=ID): LframeInlineClassSuspendLambdaCaptureThis/InlineClass;

// EXPRESSION: x
// RESULT: 2: I

// SHOW_KOTLIN_VARIABLES

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

fun main() {
    val sl = "suspend"
    val a = intArrayOf(31, 32)
    val block: suspend () -> Unit = {
        //Breakpoint!
        println(sl + a[0])
    }
    block.startCoroutine(Continuation(EmptyCoroutineContext) { it.getOrThrow() })
}

// KTIJ-41216: a suspend lambda captures a variable into a field, and the prefill uses the source name.
// VARIABLE_PATH: sl
// EVAL_EXPRESSION: sl
// EVAL_RESULT: suspend

// VARIABLE_PATH: a
// EVAL_EXPRESSION: a
// EVAL_RESULT: [31, 32]

// VARIABLE_PATH: a.0
// EVAL_EXPRESSION: (a as IntArray)[0]
// EVAL_RESULT: 31

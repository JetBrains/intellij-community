// SHOW_KOTLIN_VARIABLES

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

fun main() {
    val s = "captured"
    val n = 1
    val block: suspend () -> Unit = {
        println(s + n)
        run {
            val s = "shadow"
            val n = 2
            //Breakpoint!
            println(s + n)
        }
    }
    block.startCoroutine(Continuation(EmptyCoroutineContext) { it.getOrThrow() })
}

// KTIJ-41216: a local shadows a variable that a suspend lambda captures into a field, and the prefill evaluates to the local.
// VARIABLE_PATH: s
// EVAL_EXPRESSION: s
// EVAL_RESULT: shadow

// VARIABLE_PATH: n
// EVAL_EXPRESSION: n
// EVAL_RESULT: 2

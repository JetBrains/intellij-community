// SHOW_KOTLIN_VARIABLES

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine

var saved: Continuation<Unit>? = null

suspend fun pause() = suspendCoroutine<Unit> { saved = it }

fun main() {
    val sl = "suspend"
    val block: suspend () -> Unit = {
        pause()
        //Breakpoint!
        println(sl)
    }
    block.startCoroutine(Continuation(EmptyCoroutineContext) { it.getOrThrow() })
    saved!!.resume(Unit)
}

// KTIJ-41216: the prefill of a captured variable uses the source name after the suspend lambda resumes.
// VARIABLE_PATH: sl
// EVAL_EXPRESSION: sl
// EVAL_RESULT: suspend

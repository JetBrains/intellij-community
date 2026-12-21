// SHOW_KOTLIN_VARIABLES

package frameInlineClassInlinedLambdaCapture

@JvmInline
value class InlineClass(val a: Int)

fun call(block: () -> Unit) = block()

// The inline function regenerates the lambda for each call, and the fields of the new lambda class get the `$inlined` suffix
inline fun runInLambda(crossinline block: () -> Unit) {
    call { block() }
}

fun test(ic: InlineClass, u: UInt) {
    runInLambda {
        //Breakpoint!
        println(ic.a + u.toInt())
    }
}

fun main() {
    test(InlineClass(1), 2u)
}

// PRINT_FRAME

// EXPRESSION: ic.a
// RESULT: 1: I

// EXPRESSION: u.toInt()
// RESULT: 2: I

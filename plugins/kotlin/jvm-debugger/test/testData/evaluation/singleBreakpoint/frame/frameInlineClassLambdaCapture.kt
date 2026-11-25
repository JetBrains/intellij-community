// SHOW_KOTLIN_VARIABLES

package frameInlineClassLambdaCapture

@JvmInline
value class InlineClass(val a: Int)

fun call(block: () -> Unit) = block()

fun InlineClass.test(ic: InlineClass, u: UInt) {
    call {
        //Breakpoint!
        println(a + ic.a + u.toInt())
    }
}

fun main() {
    InlineClass(3).test(InlineClass(1), 2u)
}

// PRINT_FRAME

// EXPRESSION: ic.a
// RESULT: 1: I

// EXPRESSION: u.toInt()
// RESULT: 2: I

// EXPRESSION: a
// RESULT: 3: I

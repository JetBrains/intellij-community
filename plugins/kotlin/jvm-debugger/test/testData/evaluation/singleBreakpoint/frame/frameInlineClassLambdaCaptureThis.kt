// SHOW_KOTLIN_VARIABLES

package frameInlineClassLambdaCaptureThis

fun call(block: () -> Unit) = block()

@JvmInline
value class InlineClass(val a: Int) {
    fun member(x: Int) {
        call {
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
// RESULT: instance of frameInlineClassLambdaCaptureThis.InlineClass(id=ID): LframeInlineClassLambdaCaptureThis/InlineClass;

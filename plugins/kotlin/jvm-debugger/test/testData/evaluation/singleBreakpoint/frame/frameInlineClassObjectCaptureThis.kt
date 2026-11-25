// SHOW_KOTLIN_VARIABLES

package frameInlineClassObjectCaptureThis

@JvmInline
value class InlineClass(val a: Int) {
    fun member(x: Int) {
        val runnable = object : Runnable {
            override fun run() {
                //Breakpoint!
                println(a + x)
            }
        }
        runnable.run()
    }
}

fun main() {
    InlineClass(1).member(2)
}

// PRINT_FRAME

// EXPRESSION: a
// RESULT: 1: I

// EXPRESSION: this@InlineClass
// RESULT: instance of frameInlineClassObjectCaptureThis.InlineClass(id=ID): LframeInlineClassObjectCaptureThis/InlineClass;

// EXPRESSION: x
// RESULT: 2: I

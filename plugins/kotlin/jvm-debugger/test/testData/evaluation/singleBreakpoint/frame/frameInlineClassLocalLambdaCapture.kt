// SHOW_KOTLIN_VARIABLES

@file:OptIn(ExperimentalUnsignedTypes::class)

package frameInlineClassLocalLambdaCapture

@JvmInline
value class IntHolder(val a: Int)

fun call(f: () -> Unit) = f()

fun main() {
    val u: UInt = 1u
    val ih = IntHolder(2)
    val bytes = ubyteArrayOf(255u)
    call {
        //Breakpoint!
        println(u.toInt() + ih.a + bytes[0].toInt())
    }
}

// PRINT_FRAME

// EXPRESSION: u.toInt() + ih.a
// RESULT: 3: I

// EXPRESSION: bytes[0].toInt()
// RESULT: 255: I

// SHOW_KOTLIN_VARIABLES

@file:OptIn(ExperimentalStdlibApi::class)

package frameJvmExposeBoxedParameter

open class B {
    @JvmExposeBoxed("testExposeBoxedBoxed")
    fun testExposeBoxed(t: UInt) {
        //Breakpoint!
        println()
    }
}

fun main() {
    B().testExposeBoxed(1u)
}

// PRINT_FRAME

// EXPRESSION: t
// RESULT: instance of kotlin.UInt(id=ID): Lkotlin/UInt;

// EXPRESSION: t.toInt()
// RESULT: 1: I

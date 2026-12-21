// SHOW_KOTLIN_VARIABLES
// ENABLED_LANGUAGE_FEATURE: ContextParameters

package frameInlineClassExtensionParameters

context(_: Int, _: UInt, c1: Int, c2: UInt)
fun UInt.foo(x: Int, y: UInt) {
    val arg0 = 42
    //Breakpoint!
    println()
}

fun main() {
    context(3, 4u) {
        5u.foo(6, 7u)
    }
}

// PRINT_FRAME

// EXPRESSION: this
// RESULT: instance of kotlin.UInt(id=ID): Lkotlin/UInt;

// EXPRESSION: this.toInt()
// RESULT: 5: I

// EXPRESSION: x
// RESULT: 6: I

// EXPRESSION: y.toInt()
// RESULT: 7: I

// EXPRESSION: c1
// RESULT: 3: I

// EXPRESSION: c2.toInt()
// RESULT: 4: I

// EXPRESSION: arg0
// RESULT: 42: I

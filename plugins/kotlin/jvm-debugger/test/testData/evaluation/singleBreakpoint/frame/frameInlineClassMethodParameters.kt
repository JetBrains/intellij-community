// SHOW_KOTLIN_VARIABLES
// ENABLED_LANGUAGE_FEATURE: ContextParameters

package frameInlineClassMethodParameters

@JvmInline
value class InlineClassTest(val a: UInt) {
    context(_: Int, _: UInt, c1: Int, c2: UInt)
    fun UInt.foo(x: Int, y: UInt) {
        val arg0 = 42
        //Breakpoint!
        println()
    }

    fun callFoo() {
        context(3, 4u) {
            5u.foo(6, 7u)
        }
    }
}

fun main() {
    InlineClassTest(1u).callFoo()
}

// PRINT_FRAME

// EXPRESSION: this
// RESULT: instance of kotlin.UInt(id=ID): Lkotlin/UInt;

// EXPRESSION: this.toInt()
// RESULT: 5: I

// EXPRESSION: this@InlineClassTest
// RESULT: instance of frameInlineClassMethodParameters.InlineClassTest(id=ID): LframeInlineClassMethodParameters/InlineClassTest;

// EXPRESSION: this@InlineClassTest.a.toInt()
// RESULT: 1: I

// EXPRESSION: a.toInt()
// RESULT: 1: I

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

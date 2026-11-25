// SHOW_KOTLIN_VARIABLES
// ENABLED_LANGUAGE_FEATURE: ContextParameters

package a_

class `$-$` {
    @JvmInline
    value class `$-`(val `$-`: UInt) {
        context(_: Int, _: UInt, `$$-`: Int, `$$--`: UInt)
        fun `$-`.foo(x: Int, y: UInt) {
            val arg0 = 42
            //Breakpoint!
            println()
        }

        fun callFoo() {
            context(3, 4u) {
                `$-`(5u).foo(6, 7u)
            }
        }
    }
}

fun main() {
    `$-$`.`$-`(1u).callFoo()
}

// PRINT_FRAME

// EXPRESSION: this.`$-`.toInt()
// RESULT: 5: I

// EXPRESSION: this@`$-`.`$-`.toInt()
// RESULT: 1: I

// EXPRESSION: x
// RESULT: 6: I

// EXPRESSION: y.toInt()
// RESULT: 7: I

// EXPRESSION: `$$-`
// RESULT: 3: I

// EXPRESSION: `$$--`.toInt()
// RESULT: 4: I

// EXPRESSION: arg0
// RESULT: 42: I

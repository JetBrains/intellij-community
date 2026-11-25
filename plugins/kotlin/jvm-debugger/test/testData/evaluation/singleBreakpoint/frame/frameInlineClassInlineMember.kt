// SHOW_KOTLIN_VARIABLES

package frameInlineClassInlineMember

@JvmInline
value class InlineClass(val a: Int) {
    inline fun inlineMember(x: Int): Int {
        //Breakpoint!
        return a + x
    }
}

class Caller(val c: Int) {
    fun call(ic: InlineClass) = ic.inlineMember(c)
}

fun main() {
    Caller(2).call(InlineClass(1))
}

// PRINT_FRAME

// EXPRESSION: this
// RESULT: instance of frameInlineClassInlineMember.InlineClass(id=ID): LframeInlineClassInlineMember/InlineClass;

// EXPRESSION: a + x
// RESULT: 3: I

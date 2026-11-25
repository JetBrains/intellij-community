// SHOW_KOTLIN_VARIABLES

package frameInlineClassRefLambdaCapture

@JvmInline
value class IntHolder(val value: Int)

@JvmInline
value class StringHolder(val value: String)

fun call(f: () -> Unit) = f()

// The lambda captures the `Ref` of each variable in a field
fun main() {
    var u: UInt = 1u
    var ih = IntHolder(2)
    var sh = StringHolder("a")
    call {
        u = UInt.MAX_VALUE
        ih = IntHolder(4)
        sh = StringHolder("b")
        //Breakpoint!
        println("$u $ih $sh")
    }
}

// SET_VALUE: u = 7u

// PRINT_FRAME

// EXPRESSION: u.toInt()
// RESULT: 7: I

// EXPRESSION: ih.value
// RESULT: 4: I

// EXPRESSION: sh.value
// RESULT: "b": Ljava/lang/String;

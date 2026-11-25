// SHOW_KOTLIN_VARIABLES

@file:OptIn(ExperimentalUnsignedTypes::class)

package frameInlineClassRefLocals

@JvmInline
value class IntHolder(val value: Int)

@JvmInline
value class StringHolder(val value: String)

fun call(f: () -> Unit) = f()

// A lambda changes the variables, so a `Ref` holds the underlying value of each variable
fun main() {
    var u: UInt = 1u
    var ih = IntHolder(2)
    var sh = StringHolder("a")
    var bytes = ubyteArrayOf(1u)
    call {
        u = Int.MAX_VALUE.toUInt().inc()
        ih = IntHolder(4)
        sh = StringHolder("b")
        bytes = ubyteArrayOf(255u)
    }
    //Breakpoint!
    println("$u $ih $sh $bytes")
}

// SET_VALUE: ih = IntHolder(5)
// SET_VALUE: sh = StringHolder("c")

// PRINT_FRAME

// EXPRESSION: u.toLong()
// RESULT: 2147483648: J

// EXPRESSION: ih.value
// RESULT: 5: I

// EXPRESSION: sh.value
// RESULT: "c": Ljava/lang/String;

// EXPRESSION: bytes[0].toInt()
// RESULT: 255: I

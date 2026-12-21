// SHOW_KOTLIN_VARIABLES

@file:OptIn(ExperimentalUnsignedTypes::class)

package frameInlineClassLambdaSetValue

@JvmInline
value class IntHolder(val i: Int)

fun call(block: () -> Unit) = block()

fun test(i: IntHolder, ub: UByte, bytes: UByteArray) {
    call {
        //Breakpoint!
        println("$i $ub $bytes")
    }
}

fun main() {
    test(IntHolder(1), 1u, ubyteArrayOf(1u, 2u))
}

// SET_VALUE: i = IntHolder(2)
// SET_VALUE: ub = 255u
// SET_VALUE: bytes[1] = 255u

// PRINT_FRAME

// EXPRESSION: i.i
// RESULT: 2: I

// EXPRESSION: ub.toInt()
// RESULT: 255: I

// EXPRESSION: bytes[1].toInt()
// RESULT: 255: I

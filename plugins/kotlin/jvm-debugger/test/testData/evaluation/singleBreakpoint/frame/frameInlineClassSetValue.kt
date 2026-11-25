// SHOW_KOTLIN_VARIABLES

@file:OptIn(ExperimentalUnsignedTypes::class)

package frameInlineClassSetValue

@JvmInline
value class IntHolder(val i: Int)

@JvmInline
value class StringHolder(val s: String)

@JvmInline
value class NullableHolder(val s: String?)

fun test(i: IntHolder, s: StringHolder, n: NullableHolder, ns: StringHolder?, u: UInt, ub: UByte, ul: ULong, bytes: UByteArray, elements: UByteArray, longs: ULongArray) {
    //Breakpoint!
    println()
}

fun main() {
    test(IntHolder(1), StringHolder("a"), NullableHolder("b"), StringHolder("c"), 5u, 1u, 2u, ubyteArrayOf(1u), ubyteArrayOf(1u, 2u), ulongArrayOf(3u))
}

// SET_VALUE: i = IntHolder(2)
// SET_VALUE: s = StringHolder("x")
// SET_VALUE: n = NullableHolder(null)
// SET_VALUE: ns = null
// SET_VALUE: u = 7u
// SET_VALUE: ub = 255u
// SET_VALUE: ul = 18446744073709551615u
// SET_VALUE: bytes = ubyteArrayOf(2u, 255u)
// SET_VALUE: elements[0] = 200
// SET_VALUE: elements[1] = 255u
// SET_VALUE: longs[0] = 18446744073709551615u

// PRINT_FRAME

// EXPRESSION: i.i
// RESULT: 2: I

// EXPRESSION: s.s
// RESULT: "x": Ljava/lang/String;

// EXPRESSION: n.s
// RESULT: null: Lnull;

// EXPRESSION: ns
// RESULT: null: Lnull;

// EXPRESSION: u.toInt()
// RESULT: 7: I

// EXPRESSION: ub.toInt()
// RESULT: 255: I

// EXPRESSION: ul == ULong.MAX_VALUE
// RESULT: 1: Z

// EXPRESSION: bytes[1].toInt()
// RESULT: 255: I

// EXPRESSION: elements[0].toInt()
// RESULT: 200: I

// EXPRESSION: elements[1].toInt()
// RESULT: 255: I

// EXPRESSION: longs[0] == ULong.MAX_VALUE
// RESULT: 1: Z

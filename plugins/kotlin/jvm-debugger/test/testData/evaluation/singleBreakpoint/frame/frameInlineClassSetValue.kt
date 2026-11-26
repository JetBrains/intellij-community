// SHOW_KOTLIN_VARIABLES

@file:OptIn(ExperimentalUnsignedTypes::class)

package frameInlineClassSetValue

@JvmInline
value class IntHolder(val i: Int)

@JvmInline
value class StringHolder(val s: String)

@JvmInline
value class NullableHolder(val s: String?)

fun test(i: IntHolder, s: StringHolder, n: NullableHolder, ns: StringHolder?, u: UInt, bytes: UByteArray) {
    //Breakpoint!
    println()
}

fun main() {
    test(IntHolder(1), StringHolder("a"), NullableHolder("b"), StringHolder("c"), 5u, ubyteArrayOf(1u))
}

// The casts to Any keep KotlinValueClassToStringWrapper away:
// it waits for the EDT, which runs the modal progress of Set Value.
// SET_VALUE: i = IntHolder(2) as Any
// SET_VALUE: s = StringHolder("x") as Any
// SET_VALUE: n = NullableHolder(null) as Any
// SET_VALUE: ns = null
// SET_VALUE: u = 7u as Any
// SET_VALUE: bytes = ubyteArrayOf(2u, 255u) as Any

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

// EXPRESSION: bytes[1].toInt()
// RESULT: 255: I

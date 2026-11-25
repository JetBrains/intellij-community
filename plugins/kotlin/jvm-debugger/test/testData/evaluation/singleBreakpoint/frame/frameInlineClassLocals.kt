// SHOW_KOTLIN_VARIABLES

package frameInlineClassLocals

@JvmInline
value class IntHolder(val a: Int)

@JvmInline
value class StringHolder(val s: String)

fun main() {
    val u: UInt = 1u
    val ih = IntHolder(2)
    val sh = StringHolder("a")
    val nullableSh: StringHolder? = StringHolder("b")
    val boxed: IntHolder? = IntHolder(3)
    val (first, second) = Pair(UInt.MAX_VALUE, IntHolder(4))
    //Breakpoint!
    println("$u $ih $sh $nullableSh $boxed $first $second")
}

// PRINT_FRAME

// EXPRESSION: u.toInt() + ih.a
// RESULT: 3: I

// EXPRESSION: sh.s + nullableSh?.s
// RESULT: "ab": Ljava/lang/String;

// EXPRESSION: boxed?.a
// RESULT: instance of java.lang.Integer(id=ID): Ljava/lang/Integer;

// EXPRESSION: first == UInt.MAX_VALUE
// RESULT: 1: Z

// EXPRESSION: second.a
// RESULT: 4: I

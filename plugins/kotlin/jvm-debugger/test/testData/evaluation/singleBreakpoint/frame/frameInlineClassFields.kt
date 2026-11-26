// SHOW_KOTLIN_VARIABLES

package frameInlineClassFields

@JvmInline
value class IntHolder(val a: Int)

@JvmInline
value class StringHolder(val s: String)

// No code boxes an instance of this class, so the debugger loads the class
@JvmInline
value class NeverBoxed(val l: Long)

// A `val` field is final, so only a `var` field accepts Set Value
class Holder<T>(
    var u: UInt,
    val nullableU: UInt?,
    val array: UIntArray,
    var ih: IntHolder,
    val sh: StringHolder,
    var nullableSh: StringHolder?,
    val generic: T,
    val neverBoxed: NeverBoxed,
) {
    // Types that the JVM shows as Java types
    val n: Int = 5
    val list: List<Int> = listOf(6)
    val function: (Int) -> Int = { it }

    val customGetter: UInt
        get() = u - 1u

    val customHolderGetter: IntHolder
        get() = IntHolder(ih.a + 10)
}

object Obj {
    var objectU: UInt = 7u
    val objectHolder: IntHolder = IntHolder(8)
}

val topLevelU: UInt = 9u
val topLevelHolder: IntHolder = IntHolder(10)

fun main() {
    val holder = Holder(
        UInt.MAX_VALUE, 1u, uintArrayOf(4294967294u), IntHolder(2), StringHolder("a"), StringHolder("b"), IntHolder(3), NeverBoxed(4L)
    )
    val obj = Obj
    val capturedU: UInt = 11u
    val capturedHolder = IntHolder(12)
    // An `invokedynamic` lambda stores the captured values in fields without names, so they show the underlying values
    val lambda = { println("$capturedU $capturedHolder") }
    // An anonymous object stores the captured values in fields with encoded names
    val anonymous = object : Runnable {
        override fun run() = println("$capturedU $capturedHolder")
    }
    //Breakpoint!
    println("$holder $obj $topLevelU $topLevelHolder $lambda $anonymous")
}

// SET_VALUE: holder.u = 255u
// SET_VALUE: holder.ih = IntHolder(20)
// SET_VALUE: holder.nullableSh = StringHolder("c")
// SET_VALUE: obj.objectU = 70u

// PRINT_FRAME

// EXPRESSION: holder.u.toInt() + holder.ih.a
// RESULT: 275: I

// EXPRESSION: holder.nullableSh?.s
// RESULT: "c": Ljava/lang/String;

// EXPRESSION: Obj.objectU.toInt()
// RESULT: 70: I

// SHOW_KOTLIN_VARIABLES

@file:OptIn(ExperimentalUnsignedTypes::class)

package frameUnsignedArrayParameters

data class Test(val a: UByteArray, val b: UShortArray, val c: UIntArray, val d: ULongArray) {
    fun with(a: UByteArray, b: UShortArray, c: UIntArray, d: ULongArray): Test {
        //Breakpoint!
        return Test(a, b, c, d)
    }
}

fun main() {
    Test(ubyteArrayOf(1u), ushortArrayOf(2u), uintArrayOf(3u), ulongArrayOf(4u))
        .with(ubyteArrayOf(5u), ushortArrayOf(6u), uintArrayOf(7u), ulongArrayOf(8u))
}

// PRINT_FRAME

// EXPRESSION: "${a[0]}|${b[0]}|${c[0]}|${d[0]}"
// RESULT: "5|6|7|8": Ljava/lang/String;

// EXPRESSION: "${this.a[0]}|${this.b[0]}|${this.c[0]}|${this.d[0]}"
// RESULT: "1|2|3|4": Ljava/lang/String;

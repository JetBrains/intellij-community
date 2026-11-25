// SHOW_KOTLIN_VARIABLES

@file:OptIn(ExperimentalUnsignedTypes::class)

package frameUnsignedArrayLocals

fun main() {
    val bytes = ubyteArrayOf(253u, 254u, 255u)
    val shorts = ushortArrayOf(1u, UShort.MAX_VALUE)
    val ints = uintArrayOf(2u, UInt.MAX_VALUE)
    val longs = ulongArrayOf(3u, ULong.MAX_VALUE)
    //Breakpoint!
    println(bytes.size + shorts.size + ints.size + longs.size)
}

// SET_VALUE: bytes[0] = 200u

// PRINT_FRAME

// EXPRESSION: "${bytes[0]}|${bytes[2]}|${shorts[1]}|${ints[1]}|${longs[1]}"
// RESULT: "200|255|65535|4294967295|18446744073709551615": Ljava/lang/String;

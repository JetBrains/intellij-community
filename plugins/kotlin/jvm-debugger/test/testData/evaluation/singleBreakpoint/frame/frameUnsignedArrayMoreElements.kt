// SHOW_KOTLIN_VARIABLES
// REGISTRY: debugger.renderers.arrays.max.primitives=2

@file:OptIn(ExperimentalUnsignedTypes::class)

package frameUnsignedArrayMoreElements

fun test(bytes: UByteArray, ints: UIntArray) {
    //Breakpoint!
    println()
}

fun main() {
    test(ubyteArrayOf(1u, 2u, 255u), uintArrayOf(1u, 2u))
}

// PRINT_FRAME

// SHOW_KOTLIN_VARIABLES

@file:OptIn(ExperimentalUnsignedTypes::class)

package frameUnsignedArrayViewAs

fun call(bytes: UByteArray, block: (UByteArray) -> Unit) = block(bytes)

fun test(captured: UByteArray) {
    call(ubyteArrayOf(254u)) { parameter ->
        //Breakpoint!
        println("$captured $parameter")
    }
}

fun main() {
    test(ubyteArrayOf(255u))
}

// VIEW_AS: captured = Array
// VIEW_AS: parameter = Array

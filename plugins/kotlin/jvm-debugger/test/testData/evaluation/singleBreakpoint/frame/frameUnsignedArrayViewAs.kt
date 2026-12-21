// SHOW_KOTLIN_VARIABLES

@file:OptIn(ExperimentalUnsignedTypes::class)

package frameUnsignedArrayViewAs

fun call(bytes: UByteArray, block: (UByteArray) -> Unit) = block(bytes)

fun test(captured: UByteArray) {
    call(ubyteArrayOf(254u)) { parameter ->
        val u: UInt = 4294967295u
        val b: UByte = 255u
        val nullable: UByteArray? = ubyteArrayOf(253u)
        // A box, as the result of an evaluated expression of an unsigned array type
        val boxed: Any = ubyteArrayOf(250u)
        //Breakpoint!
        println("$captured $parameter $u $b $nullable $boxed")
    }
}

fun main() {
    test(ubyteArrayOf(255u))
}

// VIEW_AS: captured = Array
// VIEW_AS: captured = String
// VIEW_AS: captured = Auto
// VIEW_AS: parameter = Array
// VIEW_AS: parameter = String
// VIEW_AS: u = Hex
// VIEW_AS: u = Binary
// VIEW_AS: b = Hex
// VIEW_AS: parameter[0] = Hex
// VIEW_AS: parameter[0] = Binary
// VIEW_AS: parameter[0] = Primitive
// VIEW_AS: parameter[0] = Auto
// VIEW_AS: nullable = Array
// VIEW_AS: boxed = Kotlin unsigned array
// VIEW_AS: boxed[0] = Hex

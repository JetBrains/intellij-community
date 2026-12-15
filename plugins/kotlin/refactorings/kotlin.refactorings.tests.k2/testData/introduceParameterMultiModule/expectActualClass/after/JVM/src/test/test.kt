package test

actual class A actual constructor(a: Int, i: Int) {
    private val b = a + i
}

fun testJvm() {
    A(2, 1)
}

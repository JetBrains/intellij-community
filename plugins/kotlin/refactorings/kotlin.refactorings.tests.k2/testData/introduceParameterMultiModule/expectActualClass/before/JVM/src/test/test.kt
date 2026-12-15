package test

actual class A actual constructor(a: Int) {
    private val b = a + <selection>1</selection>
}

fun testJvm() {
    A(2)
}

package test

actual fun foo(a: Int, i: Int): Int {
    return a + i
}

fun testJvm() {
    foo(2, 1)
}

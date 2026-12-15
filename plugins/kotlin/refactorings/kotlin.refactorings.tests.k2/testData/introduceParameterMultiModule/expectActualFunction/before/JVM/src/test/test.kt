package test

actual fun foo(a: Int): Int {
    return a + <selection>1</selection>
}

fun testJvm() {
    foo(2)
}

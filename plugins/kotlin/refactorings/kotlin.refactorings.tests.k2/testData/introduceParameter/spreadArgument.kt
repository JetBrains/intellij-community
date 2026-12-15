// WITH_DEFAULT_VALUE: false
fun foo(vararg a: Int): Int = <selection>42</selection>

fun test(arr: IntArray) {
    foo(*arr)
}

fun bar(a: Int = 0, b: Int = 0, f: (Int) -> Int): Int = f(a + b)

fun foo() = bar(b = 1) <selection>{ it + 1 }</selection>

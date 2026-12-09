open class A

class <caret>B: A {
    // INFO: {"checked": "true"}
    val n: Int

    // INFO: {"checked": "true"}
    val m: Int

    constructor(a: Int) {
        n = a + 1
        m = a * 2
    }
}

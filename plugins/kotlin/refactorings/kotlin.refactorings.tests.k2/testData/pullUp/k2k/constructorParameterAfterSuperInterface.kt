open class A {

}

// INFO: {"checked": "true"}
interface I

class <caret>B(
        // INFO: {"checked": "true"}
        val n: Int
) : I, A()
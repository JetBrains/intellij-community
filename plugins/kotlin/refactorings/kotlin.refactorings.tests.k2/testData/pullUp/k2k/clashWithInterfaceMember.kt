// TARGET_CLASS: X
interface Z

// INFO: {"checked": "true"}
interface Y

interface X : Z {
    fun foo(): Int
    fun bar(): Int
}

class <caret>B : X, Y, Z {
    // INFO: {"checked": "true", "toAbstract": "false"}
    override fun foo() = 1

    // INFO: {"checked": "true", "toAbstract": "true"}
    override fun bar() = 2

    // INFO: {"checked": "true"}
    val p = 5
}

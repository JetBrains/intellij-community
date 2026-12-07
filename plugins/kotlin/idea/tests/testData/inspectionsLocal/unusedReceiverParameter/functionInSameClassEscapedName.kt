class Test(val str: String) {
    private fun <caret>Test.`my print`() {
        println(str)
        println(this.str)
        println(this@`my print`.str)
        println(this)
    }

    fun test(test: Test) {
        test.`my print`()
        Test("three").`my print`()
    }
}

fun main(args: Array<String>) {
    Test("one").test(Test("two"))
}

fun println(a: Any) {}

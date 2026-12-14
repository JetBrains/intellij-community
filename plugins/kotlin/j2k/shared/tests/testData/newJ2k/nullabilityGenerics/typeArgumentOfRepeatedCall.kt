import test.Api.describe

class Test {
    fun run() {
        println(describe<String>("a"))
        println(describe<String>("b"))
    }
}

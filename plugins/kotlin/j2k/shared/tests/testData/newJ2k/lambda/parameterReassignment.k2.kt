import java.util.function.Consumer

class J {
    fun foo(numbers: ArrayList<Int?>) {
        numbers.forEach(Consumer { n: Int? ->
            var n = n
            n = n!! + 1
        })
        numbers.forEach(Consumer { n: Int? ->
            var n = n
            n = n!! + 1
        })
    }

    fun removeRedundantType(): String {
        val api = LambdaApi()
        return api.apply { value -> api.describe(value) }
    }

    fun preserveOverload(): String {
        val api = LambdaApi()
        return api.apply { value: CharSequence -> api.describe(value) }
    }

    fun preserveGenericLambda(): String {
        val api = LambdaApi()
        return api.generic<String?> { value: String? -> api.describe(value!!) }
    }
}

class LambdaApi {
    fun apply(callback: (String) -> String): String = callback("value")

    fun describe(value: String): String = "string"

    fun describe(value: CharSequence): String = "sequence"

    fun <T> generic(callback: (T) -> String): String = "generic"
}

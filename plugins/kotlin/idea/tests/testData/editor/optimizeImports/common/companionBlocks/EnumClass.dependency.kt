package other

enum class E {
    A, B;

    companion {
        fun parse(s: String): E = valueOf(s)
    }
}
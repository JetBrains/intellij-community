import java.util.function.Supplier

class Test {
    fun area(gutter: Boolean): String {
        return compute<String?>(Supplier {
            if (gutter) {
                return@Supplier "gutter"
            }
            "editor"
        })!!
    }

    companion object {
        fun <T> compute(supplier: Supplier<T?>): T? {
            return supplier.get()
        }
    }
}
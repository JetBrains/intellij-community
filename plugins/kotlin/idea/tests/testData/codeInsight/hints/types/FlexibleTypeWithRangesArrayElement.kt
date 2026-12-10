// MODE: all
import java.util.Collections

private fun <T> foo(c: Class<out T>) {
    val a/*<# : |(|[FlexibleTypeWithRangesArrayElement.kt:56]T| & |[kotlin.Any:kotlin.fqn.class]Any|..|[FlexibleTypeWithRangesArrayElement.kt:56]T|) #>*/ = bar(c)[0]
}

fun <T> bar(c: Class<T>): Array<T> {
    throw Error()
}
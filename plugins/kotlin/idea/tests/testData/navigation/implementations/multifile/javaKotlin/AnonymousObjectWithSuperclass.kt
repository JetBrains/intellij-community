// KTIJ-41207
abstract class Base(val name: String)

object F {
    fun two(): Any = object : Base("x"), AnonymousObjectWithSuperclass { override fun foo() {} }
    fun one(): Any = object : AnonymousObjectWithSuperclass { override fun foo() {} }
}

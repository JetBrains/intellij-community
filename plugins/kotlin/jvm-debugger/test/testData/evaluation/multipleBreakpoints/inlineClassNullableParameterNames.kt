// SHOW_KOTLIN_VARIABLES

package inlineClassNullableParameterNames

@JvmInline
value class PrimitiveUnderlying(val i: Int)

@JvmInline
value class NullableRefUnderlying(val s: String?)

@JvmInline
value class NotNullRefUnderlying(val s: String)

@JvmInline
value class Nested(val inner: NotNullRefUnderlying)

@JvmInline
value class NestedNullable(val inner: NotNullRefUnderlying?)

@JvmInline
value class NestedBoxed(val inner: PrimitiveUnderlying?)

@JvmInline
value class Generic<T>(val t: T)

@JvmInline
value class GenericBounded<T : CharSequence>(val t: T)

@JvmInline
value class Node(val next: List<Node>?)

@JvmInline
value class BoundedByValueClass<T : PrimitiveUnderlying?>(val t: T)

@JvmInline
value class BoundedByBounded<T : BoundedByValueClass<*>?>(val t: T)

@JvmInline
value class BoundedByNonNullValueClass<T : PrimitiveUnderlying>(val t: T)

@JvmInline
value class BoundedByNullableString<T : String?>(val t: T)

fun primitive(nullable: PrimitiveUnderlying?, notNull: PrimitiveUnderlying): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "PrimitiveUnderlying(i=1)|PrimitiveUnderlying(i=2)": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|PrimitiveUnderlying(i=3)": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.i ?: 0) + notNull.i
}

fun nullableRef(nullable: NullableRefUnderlying?, notNull: NullableRefUnderlying): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "NullableRefUnderlying(s=a)|NullableRefUnderlying(s=null)": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|NullableRefUnderlying(s=b)": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.s ?: "") + (notNull.s ?: "")
}

fun notNullRef(nullable: NotNullRefUnderlying?, notNull: NotNullRefUnderlying): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "NotNullRefUnderlying(s=a)|NotNullRefUnderlying(s=b)": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|NotNullRefUnderlying(s=c)": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.s ?: "") + notNull.s
}

fun nested(nullable: Nested?, notNull: Nested): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "Nested(inner=NotNullRefUnderlying(s=a))|Nested(inner=NotNullRefUnderlying(s=b))": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|Nested(inner=NotNullRefUnderlying(s=c))": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.inner?.s ?: "") + notNull.inner.s
}

fun nestedNullable(nullable: NestedNullable?, notNull: NestedNullable): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "NestedNullable(inner=NotNullRefUnderlying(s=a))|NestedNullable(inner=null)": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|NestedNullable(inner=NotNullRefUnderlying(s=b))": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.inner?.s ?: "") + (notNull.inner?.s ?: "")
}

fun nestedBoxed(nullable: NestedBoxed?, notNull: NestedBoxed): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "NestedBoxed(inner=PrimitiveUnderlying(i=1))|NestedBoxed(inner=null)": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|NestedBoxed(inner=PrimitiveUnderlying(i=2))": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.inner?.i ?: 0) + (notNull.inner?.i ?: 0)
}

fun genericUnbounded(nullable: Generic<String>?, notNull: Generic<String>): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "Generic(t=a)|Generic(t=b)": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|Generic(t=c)": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.t ?: "") + notNull.t
}

fun genericBounded(nullable: GenericBounded<String>?, notNull: GenericBounded<String>): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "GenericBounded(t=a)|GenericBounded(t=b)": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|GenericBounded(t=c)": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.t ?: "") + notNull.t
}

fun <T : PrimitiveUnderlying> typeParameter(nullable: T?, notNull: T): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "PrimitiveUnderlying(i=1)|PrimitiveUnderlying(i=2)": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|PrimitiveUnderlying(i=3)": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.i ?: 0) + notNull.i
}

fun viaTypeArgument(nullable: Generic<Generic<String>>?, notNull: Generic<Generic<String>>): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "Generic(t=Generic(t=a))|Generic(t=Generic(t=b))": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|Generic(t=Generic(t=c))": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.t?.t ?: "") + notNull.t.t
}

fun viaIndirection(nullable: Node?, notNull: Node): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "Node(next=[Node(next=null)])|Node(next=null)": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|Node(next=[])": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.next?.size ?: 0) + (notNull.next?.size ?: 0)
}

fun boundedByValueClass(nullable: BoundedByValueClass<PrimitiveUnderlying?>?, notNull: BoundedByValueClass<PrimitiveUnderlying?>): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "BoundedByValueClass(t=PrimitiveUnderlying(i=1))|BoundedByValueClass(t=null)": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|BoundedByValueClass(t=PrimitiveUnderlying(i=2))": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.t?.i ?: 0) + (notNull.t?.i ?: 0)
}

fun boundedByBounded(nullable: BoundedByBounded<BoundedByValueClass<PrimitiveUnderlying?>?>?, notNull: BoundedByBounded<BoundedByValueClass<PrimitiveUnderlying?>?>): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "BoundedByBounded(t=BoundedByValueClass(t=PrimitiveUnderlying(i=1)))|BoundedByBounded(t=null)": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|BoundedByBounded(t=BoundedByValueClass(t=null))": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.t?.t?.i ?: 0) + (notNull.t?.t?.i ?: 0)
}

fun boundedByNonNullValueClass(nullable: BoundedByNonNullValueClass<PrimitiveUnderlying>?, notNull: BoundedByNonNullValueClass<PrimitiveUnderlying>): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "BoundedByNonNullValueClass(t=PrimitiveUnderlying(i=1))|BoundedByNonNullValueClass(t=PrimitiveUnderlying(i=2))": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|BoundedByNonNullValueClass(t=PrimitiveUnderlying(i=3))": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.t?.i ?: 0) + notNull.t.i
}

fun boundedByNullableString(nullable: BoundedByNullableString<String?>?, notNull: BoundedByNullableString<String?>): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "BoundedByNullableString(t=a)|BoundedByNullableString(t=null)": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|BoundedByNullableString(t=b)": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.t ?: "") + (notNull.t ?: "")
}

fun boundedByNullableStringNotNullArgument(nullable: BoundedByNullableString<String>?, notNull: BoundedByNullableString<String>): Any {
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "BoundedByNullableString(t=a)|BoundedByNullableString(t=b)": Ljava/lang/String;
    // EXPRESSION: "$nullable|$notNull"
    // RESULT: "null|BoundedByNullableString(t=c)": Ljava/lang/String;
    //Breakpoint!
    return (nullable?.t ?: "") + notNull.t
}

fun main() {
    primitive(PrimitiveUnderlying(1), PrimitiveUnderlying(2))
    primitive(null, PrimitiveUnderlying(3))
    nullableRef(NullableRefUnderlying("a"), NullableRefUnderlying(null))
    nullableRef(null, NullableRefUnderlying("b"))
    notNullRef(NotNullRefUnderlying("a"), NotNullRefUnderlying("b"))
    notNullRef(null, NotNullRefUnderlying("c"))
    nested(Nested(NotNullRefUnderlying("a")), Nested(NotNullRefUnderlying("b")))
    nested(null, Nested(NotNullRefUnderlying("c")))
    nestedNullable(NestedNullable(NotNullRefUnderlying("a")), NestedNullable(null))
    nestedNullable(null, NestedNullable(NotNullRefUnderlying("b")))
    nestedBoxed(NestedBoxed(PrimitiveUnderlying(1)), NestedBoxed(null))
    nestedBoxed(null, NestedBoxed(PrimitiveUnderlying(2)))
    genericUnbounded(Generic("a"), Generic("b"))
    genericUnbounded(null, Generic("c"))
    genericBounded(GenericBounded("a"), GenericBounded("b"))
    genericBounded(null, GenericBounded("c"))
    typeParameter(PrimitiveUnderlying(1), PrimitiveUnderlying(2))
    typeParameter(null, PrimitiveUnderlying(3))
    viaTypeArgument(Generic(Generic("a")), Generic(Generic("b")))
    viaTypeArgument(null, Generic(Generic("c")))
    viaIndirection(Node(listOf(Node(null))), Node(null))
    viaIndirection(null, Node(emptyList()))
    boundedByValueClass(BoundedByValueClass(PrimitiveUnderlying(1)), BoundedByValueClass(null))
    boundedByValueClass(null, BoundedByValueClass(PrimitiveUnderlying(2)))
    boundedByBounded(BoundedByBounded(BoundedByValueClass(PrimitiveUnderlying(1))), BoundedByBounded(null))
    boundedByBounded(null, BoundedByBounded(BoundedByValueClass(null)))
    boundedByNonNullValueClass(BoundedByNonNullValueClass(PrimitiveUnderlying(1)), BoundedByNonNullValueClass(PrimitiveUnderlying(2)))
    boundedByNonNullValueClass(null, BoundedByNonNullValueClass(PrimitiveUnderlying(3)))
    boundedByNullableString(BoundedByNullableString("a"), BoundedByNullableString(null))
    boundedByNullableString(null, BoundedByNullableString("b"))
    boundedByNullableStringNotNullArgument(BoundedByNullableString("a"), BoundedByNullableString("b"))
    boundedByNullableStringNotNullArgument(null, BoundedByNullableString("c"))
}

// PRINT_FRAME

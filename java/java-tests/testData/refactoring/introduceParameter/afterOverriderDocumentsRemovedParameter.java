abstract class Base {
    abstract int foo(int anObject);
}
class A extends Base {
    int foo(int anObject) {
        return anObject;
    }
}
class B extends Base {
    /**
     *
     * @param anObject
     */
    int foo(int anObject) {
        return 0;
    }
}

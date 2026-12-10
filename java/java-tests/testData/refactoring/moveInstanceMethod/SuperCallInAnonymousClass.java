public class A {
    public String <caret>m(B b) {
        return new Object() {
            @Override
            public String toString() {
                return super.toString();
            }
        }.toString();
    }
}
class B {
}

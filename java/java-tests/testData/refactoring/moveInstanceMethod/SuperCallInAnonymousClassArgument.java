public class OriginalClass {
    public int m() {
        return 1;
    }
    public class C extends OriginalClass {
        public Object <caret>m(B b) {
            return new Holder(super.m()) {};
        }
    }
}
class Holder {
    Holder(int value) {}
}
class B {
}

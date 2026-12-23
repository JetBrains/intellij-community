class C {
    String getTitle() { return ""; }

    void test() {
        System.out.println("title");
        String expr = getTitle();
        String a = expr;
        String b = expr;
    }
}
class Stage {
    public void context(Acceptor acceptor) {
        acceptor.acceptFace(new Face() {
            @Override
            public void subject(String p) {
                System.out.println(p);
            }
        });
        acceptor.setFace(new Face() {
            @Override
            public void subject(String p) {
                System.out.println(p);
            }
        });
    }

    public void lambdas(Acceptor acceptor) {
        acceptor.acceptFace(p -> System.out.println(p));
        acceptor.acceptFaces(p -> System.out.println(p), p -> System.out.println(p));
        acceptor.acceptPrefixed("prefix", p -> System.out.println(p));
        acceptor.acceptObject((Face) p -> System.out.println(p));
        acceptor.select((IntFace) p -> 1);
    }
}

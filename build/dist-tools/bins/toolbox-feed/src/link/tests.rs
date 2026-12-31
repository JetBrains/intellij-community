use testkit::{TempDir, read_text};

use super::*;

#[test]
fn writes_the_link_and_the_page() {
    let directory = TempDir::new();
    write(
        directory.path(),
        "https://server/download/Feed_Build/1:id",
        "CLion_271.6438.feed.xz.signed",
    )
    .unwrap();

    let link = "jetbrains://toolbox/feedjet?url=https%3A%2F%2Fserver%2Fdownload%2FFeed_Build%2F1%3Aid%2Ffeed%2Ffeeds%2FCLion_271.6438.feed.xz.signed";
    assert_eq!(read_text(directory.join("feed_link.txt")), link);
    let page = read_text(directory.join("toolbox.feedjet.html"));
    assert!(page.contains(&format!(r#"<a href="{link}" class="install-button">"#)), "{page}");
    assert!(!page.contains(LINK_MARKER), "{page}");
}

#[test]
fn encodes_each_reserved_byte() {
    assert_eq!(percent_encode("a-b._c/d:é &+%"), "a-b._c%2Fd%3A%C3%A9%20%26%2B%25");
}

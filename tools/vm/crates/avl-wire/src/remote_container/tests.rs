use pretty_assertions::assert_eq;

use super::*;

// The bridge of the lane IDE reads the file with these two names, so the text of the file is a contract.
#[test]
fn the_file_is_one_json_line_with_the_address_and_the_host_name() {
    let remote = RemoteContainer {
        address: "agent@172.17.0.3".to_owned(),
        host_name: "air-docker-1-remote".to_owned(),
    };
    let text = remote.file_text();
    assert_eq!(text, "{\"address\":\"agent@172.17.0.3\",\"hostName\":\"air-docker-1-remote\"}\n");
    assert_eq!(serde_json::from_str::<RemoteContainer>(&text).unwrap(), remote);
    assert_eq!(serde_json::to_string(&remote).unwrap(), text.trim_end());
}

#[test]
fn the_file_is_outside_every_home() {
    assert_eq!(FILE, "/etc/air-remote-container.json");
}

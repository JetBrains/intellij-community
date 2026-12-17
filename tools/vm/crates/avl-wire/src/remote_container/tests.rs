use pretty_assertions::assert_eq;

use super::*;

fn access() -> RemoteAccess {
    RemoteAccess {
        user: "agent".to_owned(),
        host: "172.17.0.3".to_owned(),
        host_name: "air-docker-1-remote".to_owned(),
        host_key: "ssh-ed25519 AAAAhost".to_owned(),
        client_key: "-----BEGIN OPENSSH PRIVATE KEY-----\nAAAAclient\n-----END OPENSSH PRIVATE KEY-----\n".to_owned(),
    }
}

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

// The lane IDE has the config directory of its context, so a name below it needs no home and no path of the machine.
#[test]
fn the_file_is_below_the_config_directory_of_the_ide() {
    assert_eq!(FILE, "air-ui-test/remote-container.json");
}

// The lane IDE opens the project by this path, and the agent runs in the directory behind it.
#[test]
fn the_project_of_a_context_is_below_the_home_of_the_account_and_the_ide_names_it_through_the_ssh_eel() {
    let access = access();
    assert_eq!(access.home(), "/home/agent");
    let root = access.project_root("air-ui-0123456789abcdef");
    assert_eq!(root, "/home/agent/air-lane-project/air-ui-0123456789abcdef");
    assert_eq!(
        access.container().ide_path(&format!("{root}/plain-project")),
        "/$ssh.ij-u$agent@172.17.0.3/home/agent/air-lane-project/air-ui-0123456789abcdef/plain-project"
    );
}

#[test]
fn the_file_of_an_access_names_the_account_at_the_address() {
    assert_eq!(
        access().container(),
        RemoteContainer {
            address: "agent@172.17.0.3".to_owned(),
            host_name: "air-docker-1-remote".to_owned(),
        }
    );
}

#[test]
fn an_access_is_one_json_object_that_reads_back() {
    let access = access();
    let encoded = serde_json::to_string(&access).unwrap();
    assert_eq!(
        encoded,
        "{\"user\":\"agent\",\"host\":\"172.17.0.3\",\"hostName\":\"air-docker-1-remote\",\"hostKey\":\"ssh-ed25519 AAAAhost\",\
         \"clientKey\":\"-----BEGIN OPENSSH PRIVATE KEY-----\\nAAAAclient\\n-----END OPENSSH PRIVATE KEY-----\\n\"}"
    );
    assert_eq!(serde_json::from_str::<RemoteAccess>(&encoded).unwrap(), access);
}

// A debug line of a run request must not hold the secret of the run.
#[test]
fn the_debug_text_of_an_access_leaves_the_client_key_out() {
    let text = format!("{:?}", access());
    assert!(!text.contains("AAAAclient"), "{text}");
    assert!(text.contains("172.17.0.3") && text.contains("ssh-ed25519 AAAAhost"), "{text}");
}

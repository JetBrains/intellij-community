use pretty_assertions::assert_eq;

use super::*;

/// The worker trusts the host key of the remote container at its address alone.
#[test]
fn known_hosts_names_the_host_key_at_the_address() {
    assert_eq!(
        known_hosts("172.17.0.3", "ssh-ed25519 AAAAC3Nza"),
        "172.17.0.3 ssh-ed25519 AAAAC3Nza\n"
    );
}

/// The configuration names the account and the key for the address of the remote container, and for no other host.
#[test]
fn the_ssh_config_names_the_account_and_the_key_for_the_address_alone() {
    assert_eq!(
        ssh_config("172.17.0.3"),
        "Host 172.17.0.3\n    User agent\n    IdentityFile ~/.ssh/id_ed25519\n    IdentitiesOnly yes\n"
    );
}

/// The login never prompts: a missing key or an unknown host key is an exit code.
#[test]
fn the_login_is_a_batch_login_at_the_address() {
    assert_eq!(
        login_argv("agent@172.17.0.3").join(" "),
        "/usr/bin/ssh -o BatchMode=yes -o ConnectTimeout=5 agent@172.17.0.3 /bin/true"
    );
}

/// Only the Docker engine of the host has a remote container. A Tart worker and a worker on the Apple `container`
/// engine refuse before any engine call, so the run names the cause and starts no test.
#[cfg(unix)]
#[tokio::test]
async fn a_worker_without_the_docker_engine_of_the_host_refuses_a_remote_container() {
    use crate::worker::hypervisor::is_unsupported;
    use crate::worker::testing::{Fixture, ctx};

    for fixture in [Fixture::macos(), Fixture::docker_container()] {
        let lease = fixture.new_lease(fixture.worker(0), "token", "holder");
        let refusal = fixture.manager.ensure_remote_container(&ctx(), &lease).await.unwrap_err();
        assert!(is_unsupported(&refusal), "{refusal:?}");
        assert!(refusal.message.contains("--remote-project"), "{}", refusal.message);
        assert_eq!(fixture.fake.calls(), Vec::<String>::new());
    }
}

/// An iteration without the flag removes the file of a worker that has a remote container, and sends no guest
/// command to a worker that has none.
#[tokio::test]
async fn a_run_without_the_flag_removes_the_file_only_from_a_worker_with_a_remote_container() {
    use crate::worker::testing::{Fixture, ctx};

    let fixture = Fixture::docker();
    let worker = fixture.worker(0);
    let lease = fixture.new_lease(worker, "token", "holder");
    fixture.manager.forget_remote_container(&ctx(), &lease).await.unwrap();
    assert_eq!(fixture.guest.lines(), Vec::<String>::new());

    let record = fixture.settings.docker_remote_record_path(worker);
    std::fs::create_dir_all(record.parent().unwrap()).unwrap();
    std::fs::write(&record, "{}").unwrap();
    fixture.manager.forget_remote_container(&ctx(), &lease).await.unwrap();
    let lines = fixture.guest.lines();
    assert_eq!(lines.len(), 1, "{lines:#?}");
    assert!(lines[0].ends_with("/bin/rm -f /etc/air-remote-container.json"), "{lines:#?}");
}

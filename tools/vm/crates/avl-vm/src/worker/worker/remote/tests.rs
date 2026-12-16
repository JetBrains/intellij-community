/// Only the Docker engine of the host has a remote container. A Tart worker and a worker on the Apple `container`
/// engine refuse before any engine call, so the run names the cause and starts no test.
#[cfg(unix)]
#[tokio::test]
async fn a_worker_without_the_docker_engine_of_the_host_refuses_a_remote_container() {
    use pretty_assertions::assert_eq;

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

/// A cancellation during the wait for the keys of the remote container answers the refusal of an interrupted
/// operation, not the refusal of a remote container that made no keys.
#[cfg(unix)]
#[tokio::test]
async fn a_cancelled_wait_for_the_keys_of_the_remote_container_is_an_interrupted_start() {
    use std::time::Duration;

    use avl_host_sys::Ctx;
    use pretty_assertions::assert_eq;
    use tokio_util::sync::CancellationToken;

    use crate::worker::testing::Fixture;

    let fixture = Fixture::docker();
    let lease = fixture.new_lease(fixture.worker(0), "token", "holder");
    let token = CancellationToken::new();
    let context = Ctx::new(token.clone());
    let start = fixture.manager.ensure_remote_container(&context, &lease);
    let cancel = async {
        // The fake container makes no keys, so the first read of them starts the wait.
        while !fixture.fake.saw_call_containing("/bin/cat /etc/air-remote/host_key.pub") {
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        token.cancel();
    };
    let (access, ()) = tokio::join!(start, cancel);
    let refusal = access.unwrap_err();
    assert_eq!(
        (&*refusal.code, refusal.message.as_str()),
        (
            "worker_interrupted",
            "a cancellation interrupted the start of the remote container of air-docker-1"
        )
    );
}

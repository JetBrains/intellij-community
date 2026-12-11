use super::*;

mod container_backend;
mod docker_backend;
mod hosts;
mod pools;
mod refusals;
mod settings;

const WORKSPACE: &str = "/repo/community/tools/vm";

/// Every test names its whole environment, so a default under test is a default and not something inherited
/// from the shell. `HOME` is always named: the runtime root and the Tart home are built from it.
fn env(pairs: &[(&str, &str)]) -> Environment {
    let mut environment = Environment::from_pairs([("HOME", "/Users/air")]);
    for (name, value) in pairs {
        environment.set(*name, *value);
    }
    environment
}

/// The host the tests of a Tart or a Parallels pool resolve on: this host, or a Linux host where this host is
/// Windows, which drives neither. So every such test runs on every host, and a macOS or a Linux host resolves as the
/// controller there does.
const POOL_HOST: HostOs = match HostOs::CURRENT {
    HostOs::Windows => HostOs::Linux,
    host => host,
};

fn tart_macos() -> Selection {
    Selection {
        backend: Backend::Tart,
        guest_os: GuestOs::Macos,
    }
}

fn parallels() -> Selection {
    Selection {
        backend: Backend::Parallels,
        guest_os: GuestOs::Macos,
    }
}

fn docker() -> Selection {
    Selection {
        backend: Backend::Docker,
        guest_os: GuestOs::Linux,
    }
}

/// macOS 15 on Apple silicon: the release a macOS host of these tests resolves on, unless a test names another. It
/// keeps the host engine.
const MACOS_15: MacosHost = MacosHost {
    major: 15,
    apple_silicon: true,
};

/// macOS 26 on Apple silicon: the first release that runs Apple `container` by default.
const MACOS_26: MacosHost = MacosHost {
    major: 26,
    apple_silicon: true,
};
fn container_linux() -> Selection {
    Selection {
        backend: Backend::ContainerLinux,
        guest_os: GuestOs::Linux,
    }
}

/// The memory of the host every test loads on: 64 GiB, which gives the Apple `container` pool its floor of two slots,
/// as `FIXTURE_HOST_MEMORY_MIB` of the host testkit does.
const HOST_MEMORY_MIB: u64 = 64 * 1024;

/// The facts of a host of the release `macos` and of [`HOST_MEMORY_MIB`].
const fn facts(macos: MacosHost) -> HostFacts {
    HostFacts {
        macos: Some(macos),
        memory_mib: Some(HOST_MEMORY_MIB),
    }
}

fn load(selection: Selection, environment: &Environment) -> Config {
    load_on(POOL_HOST, selection, environment)
}

fn load_on(host: HostOs, selection: Selection, environment: &Environment) -> Config {
    load_on_release(host, MACOS_15, selection, environment)
}

fn load_on_release(host: HostOs, macos: MacosHost, selection: Selection, environment: &Environment) -> Config {
    Config::load_on(host, facts(macos), selection, environment, Path::new(WORKSPACE))
        .unwrap_or_else(|refusal| panic!("the environment was refused on {host}: {refusal:?}"))
}

fn refuse_on(host: HostOs, selection: Selection, environment: &Environment) -> Refusal {
    refuse_on_release(host, MACOS_15, selection, environment)
}

fn refuse_on_release(host: HostOs, macos: MacosHost, selection: Selection, environment: &Environment) -> Refusal {
    match Config::load_on(host, facts(macos), selection, environment, Path::new(WORKSPACE)) {
        Ok(config) => panic!("the environment was accepted on {host}: {config:?}"),
        Err(refusal) => refusal,
    }
}

fn refuse(selection: Selection, environment: &Environment) -> Refusal {
    refuse_on(POOL_HOST, selection, environment)
}

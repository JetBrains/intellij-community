//! The build and the install of the site, its staleness and its pinned pnpm.

use pretty_assertions::assert_eq;

use super::*;

// --- the site build ------------------------------------------------------------------------------------------

/// A docs project with one source file, touched at the given time.
fn site_project(scratch: &Scratch, source_time: SystemTime) -> PathBuf {
    let project = scratch.dir();
    write_file(&project.join("package.json"), b"{}");
    let source = project.join(SITE_SOURCES_DIR).join("main.tsx");
    write_file(&source, b"export {}");
    set_modified(&source, source_time);
    project
}

fn build_site(
    run: impl Fn(PathBuf, BuildOutput) -> futures::future::BoxFuture<'static, Result<(), Refusal>> + Send + Sync + 'static,
) -> state::BuildSite {
    Arc::new(move |project, _kernel, output, _cancel| run(project, output))
}

#[tokio::test(flavor = "multi_thread")]
async fn the_site_is_built_once_while_the_placeholder_says_so() {
    let scratch = Scratch::default();
    let mut settings = test_settings(&scratch, vec![Root::new(RootKind::Flag, scratch.dir())]);
    settings.site_project = Some(site_project(&scratch, SystemTime::now()));
    let site = settings.site_dir.clone().expect("the test names a site");
    let release = Arc::new(tokio::sync::Notify::new());
    let builds = Arc::new(AtomicUsize::new(0));
    settings.build_site = {
        let (release, builds) = (Arc::clone(&release), Arc::clone(&builds));
        build_site(move |_, output| {
            let (release, builds, site) = (Arc::clone(&release), Arc::clone(&builds), site.clone());
            Box::pin(async move {
                builds.fetch_add(1, Ordering::SeqCst);
                output("vite building for production...\n");
                release.notified().await;
                write_file(&site.join("index.html"), b"<!doctype html><title>air</title>");
                Ok(())
            })
        })
    };
    let served = start_server(settings).await;
    let building = tokio::spawn(Arc::clone(&served.server).build_site_once(CancellationToken::new()));
    let html = [("accept", "text/html")];
    // The server is building before the build writes its first line, so a page that says so without that line is
    // still early, and the poll goes on.
    let deadline = tokio::time::Instant::now() + Duration::from_secs(5);
    let page = loop {
        let page = served.get("/air/runs", &html).await.text();
        if page.contains("is building") && page.contains("vite building for production") {
            break page;
        }
        assert!(
            tokio::time::Instant::now() < deadline,
            "the placeholder never said the site is building with the first line of the build: {page}"
        );
        tokio::time::sleep(Duration::from_millis(20)).await;
    };
    assert!(page.contains(r#"http-equiv="refresh""#), "{page}");
    release.notify_one();
    building.await.expect("the build did not panic");
    let page = served.get("/air/runs", &html).await;
    assert_eq!(page.status, StatusCode::OK);
    assert!(
        page.text().contains("<title>air</title>"),
        "after the build /air/runs answered {}",
        page.text()
    );
    Arc::clone(&served.server).build_site_once(CancellationToken::new()).await;
    assert_eq!(builds.load(Ordering::SeqCst), 1, "a current site is not built again");
}

#[tokio::test(flavor = "multi_thread")]
async fn a_failed_site_build_says_why() {
    let scratch = Scratch::default();
    let mut settings = test_settings(&scratch, vec![Root::new(RootKind::Flag, scratch.dir())]);
    settings.site_project = Some(site_project(&scratch, SystemTime::now()));
    settings.build_site = build_site(|project, output| {
        Box::pin(async move {
            output("error: harvest failed on Foo.kt\n");
            Err(Refusal::new(
                code::SITE_BUILD_FAILED,
                Exit::Broken,
                format!("pnpm --dir {} build: exit status 1", project.display()),
            ))
        })
    });
    let served = start_server(settings).await;
    Arc::clone(&served.server).build_site_once(CancellationToken::new()).await;
    let page = served.get("/air/runs", &[("accept", "text/html")]).await.text();
    for want in ["did not build", "exit status 1", "harvest failed on Foo.kt"] {
        assert!(page.contains(want), "the failure placeholder lacks {want:?}: {page}");
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn a_current_site_is_not_built() {
    let scratch = Scratch::default();
    let mut settings = test_settings(&scratch, vec![Root::new(RootKind::Flag, scratch.dir())]);
    settings.site_project = Some(site_project(&scratch, SystemTime::now() - Duration::from_hours(1)));
    let site = settings.site_dir.clone().expect("the test names a site");
    write_file(&site.join("index.html"), b"<!doctype html>");
    let built = Arc::new(AtomicBool::new(false));
    settings.build_site = {
        let built = Arc::clone(&built);
        build_site(move |_, _| {
            built.store(true, Ordering::SeqCst);
            Box::pin(async { Ok(()) })
        })
    };
    let served = start_server(settings).await;
    Arc::clone(&served.server).build_site_once(CancellationToken::new()).await;
    assert!(!built.load(Ordering::SeqCst), "a current site was built");

    let stale = site_project(&scratch, SystemTime::now() + Duration::from_hours(1));
    assert_eq!(
        site_needs_build(Some(&stale), None, Some(&site)),
        Some("the site is older than its sources")
    );
    assert_eq!(
        site_needs_build(Some(&scratch.dir()), None, Some(&site)),
        None,
        "a directory without package.json"
    );
}

// --- the site build's steps ----------------------------------------------------------------------------------

#[test]
fn the_site_is_installed_before_it_is_built_when_its_dependencies_are_missing() {
    let tools = SiteTools::Pinned {
        node: PathBuf::from("/tools/node/bin/node"),
        pnpm: PathBuf::from("/tools/pnpm/pnpm"),
    };
    let project = Path::new("/repo/plugins/air/docs");

    let steps = site_steps(&tools, &[project], project);
    assert_eq!(
        steps.iter().map(|step| step.label.as_str()).collect::<Vec<_>>(),
        [
            "pnpm --dir /repo/plugins/air/docs install --frozen-lockfile",
            "pnpm --dir /repo/plugins/air/docs build",
        ]
    );
    for step in &steps {
        assert_eq!(step.program, PathBuf::from("/tools/pnpm/pnpm"));
        assert_eq!(
            step.path_prefix.as_deref(),
            Some(Path::new("/tools/node/bin")),
            "the pinned node's directory goes first on the PATH"
        );
    }
    assert_eq!(
        steps[0].args,
        ["--dir", "/repo/plugins/air/docs", "install", "--frozen-lockfile"].map(OsString::from)
    );

    let built_only = site_steps(&tools, &[], project);
    assert_eq!(
        built_only.iter().map(|step| step.label.as_str()).collect::<Vec<_>>(),
        ["pnpm --dir /repo/plugins/air/docs build"],
        "a project with node_modules is not installed again"
    );
}

#[test]
fn the_kernel_is_installed_before_the_project_that_links_it() {
    let tools = SiteTools::Pinned {
        node: PathBuf::from("/tools/node/bin/node"),
        pnpm: PathBuf::from("/tools/pnpm/pnpm"),
    };
    let kernel = Path::new("/repo/community/tools/docs-site");
    let project = Path::new("/repo/plugins/air/docs");

    let steps = site_steps(&tools, &[kernel, project], project);
    assert_eq!(
        steps.iter().map(|step| step.label.as_str()).collect::<Vec<_>>(),
        [
            "pnpm --dir /repo/community/tools/docs-site install --frozen-lockfile",
            "pnpm --dir /repo/plugins/air/docs install --frozen-lockfile",
            "pnpm --dir /repo/plugins/air/docs build",
        ]
    );
    assert_eq!(
        steps[0].args,
        ["--dir", "/repo/community/tools/docs-site", "install", "--frozen-lockfile"].map(OsString::from)
    );
    assert_eq!(steps[2].args, ["--dir", "/repo/plugins/air/docs", "build"].map(OsString::from));
}

#[test]
fn only_a_directory_without_node_modules_is_installed() {
    let scratch = Scratch::default();
    let kernel = scratch.dir().join("kernel");
    let project = scratch.dir().join("docs");
    write_file(&kernel.join("package.json"), b"{}");
    write_file(&project.join("package.json"), b"{}");

    assert_eq!(site_installs(&project, Some(&kernel)), [kernel.as_path(), project.as_path()]);

    fs::create_dir_all(kernel.join("node_modules")).expect("the kernel's node_modules");
    assert_eq!(
        site_installs(&project, Some(&kernel)),
        [project.as_path()],
        "an installed kernel is not installed again"
    );

    fs::create_dir_all(project.join("node_modules")).expect("the project's node_modules");
    assert!(site_installs(&project, Some(&kernel)).is_empty(), "nothing is missing");

    let no_kernel = scratch.dir().join("no-kernel");
    fs::create_dir_all(&no_kernel).expect("a directory without package.json");
    fs::remove_dir_all(project.join("node_modules")).expect("drop the project's node_modules");
    assert_eq!(
        site_installs(&project, Some(&no_kernel)),
        [project.as_path()],
        "a kernel without package.json is not installed"
    );
    assert_eq!(site_installs(&project, None), [project.as_path()]);
}

#[test]
fn the_staleness_check_reads_the_kernel_sources_too() {
    let kernel = Path::new("/repo/community/tools/docs-site");
    let project = Path::new("/repo/plugins/air/docs");
    assert_eq!(
        site_source_dirs(project, Some(kernel)),
        [
            "/repo/plugins/air/docs/src",
            "/repo/community/tools/docs-site/src",
            "/repo/community/tools/docs-site/scripts",
            "/repo/community/tools/docs-site/styles",
        ]
        .map(PathBuf::from)
    );
    assert_eq!(site_source_dirs(project, None), [PathBuf::from("/repo/plugins/air/docs/src")]);
}

#[test]
fn a_kernel_edit_makes_the_site_stale() {
    for dir in KERNEL_SOURCES_DIRS {
        let scratch = Scratch::default();
        let project = site_project(&scratch, SystemTime::now() - Duration::from_hours(2));
        let site = scratch.dir().join("site");
        let index = site.join("index.html");
        write_file(&index, b"<!doctype html>");
        set_modified(&index, SystemTime::now() - Duration::from_hours(1));
        let kernel = scratch.dir().join("kernel");
        let source = kernel.join(dir).join("edited.ts");
        write_file(&source, b"export {}");
        set_modified(&source, SystemTime::now() - Duration::from_hours(2));
        assert_eq!(
            site_needs_build(Some(&project), Some(&kernel), Some(&site)),
            None,
            "{dir}: nothing is newer"
        );

        set_modified(&source, SystemTime::now());
        assert_eq!(
            site_needs_build(Some(&project), Some(&kernel), Some(&site)),
            Some("the site is older than its sources"),
            "{dir}: a kernel file newer than the site"
        );
        assert_eq!(
            site_needs_build(Some(&project), None, Some(&site)),
            None,
            "{dir}: without the kernel only the project's sources count"
        );
    }
}

#[test]
fn outside_a_checkout_the_site_is_built_with_the_pnpm_on_the_path() {
    let steps = site_steps(&SiteTools::Path, &[], Path::new("/docs"));
    assert_eq!(steps.len(), 1);
    assert_eq!(steps[0].program, PathBuf::from(PATH_PNPM));
    assert_eq!(steps[0].path_prefix, None, "the PATH is left as it is");
}

/// A script at `path`, executable.
#[cfg(unix)]
fn write_script(path: &Path, text: &str) {
    use std::os::unix::fs::PermissionsExt;
    write_file(path, text.as_bytes());
    fs::set_permissions(path, fs::Permissions::from_mode(0o755)).expect("chmod");
}

/// A build output that keeps every chunk.
#[cfg(unix)]
fn kept_output() -> (BuildOutput, Arc<Mutex<Vec<String>>>) {
    let lines = Arc::new(Mutex::new(Vec::new()));
    let kept = Arc::clone(&lines);
    let output: BuildOutput = Arc::new(move |chunk: &str| {
        kept.lock().expect("the output lock").push(chunk.to_owned());
    });
    (output, lines)
}

// The pinned pnpm runs both steps in order, and its scripts see the pinned node first on the PATH.
#[cfg(unix)]
#[tokio::test(flavor = "multi_thread")]
async fn the_pinned_pnpm_runs_each_step_with_the_pinned_node_first_on_the_path() {
    let scratch = Scratch::default();
    let node = scratch.dir().join("tools/node/bin/node");
    write_script(&node, "#!/bin/sh\nexit 0\n");
    let calls = scratch.dir().join("calls");
    let pnpm = scratch.dir().join("tools/pnpm/pnpm");
    write_script(
        &pnpm,
        &format!("#!/bin/sh\necho \"$*\" >> {calls}\necho \"PATH=$PATH\"\n", calls = calls.display()),
    );
    let project = scratch.dir().join("docs");
    fs::create_dir_all(&project).expect("the project");
    let (output, lines) = kept_output();

    let tools = SiteTools::Pinned { node: node.clone(), pnpm };
    build_site_with(&tools, &[&project], &project, &output, &CancellationToken::new())
        .await
        .expect("both steps pass");

    assert_eq!(
        fs::read_to_string(&calls).expect("pnpm was called"),
        format!(
            "--dir {project} install --frozen-lockfile\n--dir {project} build\n",
            project = project.display()
        )
    );
    let joined = lines.lock().expect("the output lock").join("\n");
    let node_dir = node.parent().expect("bin").display().to_string();
    assert!(
        joined.contains(&format!("PATH={node_dir}:")),
        "pnpm's scripts must find the pinned node first: {joined}"
    );
    assert!(
        joined.contains(&format!("$ pnpm --dir {} install --frozen-lockfile", project.display())),
        "each step is announced: {joined}"
    );
}

// A step that fails names itself with its exit status, and the next step does not run.
#[cfg(unix)]
#[tokio::test(flavor = "multi_thread")]
async fn a_failing_install_stops_the_build_and_names_the_step() {
    let scratch = Scratch::default();
    let node = scratch.dir().join("node");
    write_script(&node, "#!/bin/sh\nexit 0\n");
    let calls = scratch.dir().join("calls");
    let pnpm = scratch.dir().join("pnpm");
    write_script(
        &pnpm,
        &format!(
            "#!/bin/sh\necho \"$*\" >> {calls}\n[ \"$3\" = install ] && exit 3\nexit 0\n",
            calls = calls.display()
        ),
    );
    let project = scratch.dir().join("docs");
    fs::create_dir_all(&project).expect("the project");
    let (output, _lines) = kept_output();

    let tools = SiteTools::Pinned { node, pnpm };
    let failed = build_site_with(&tools, &[&project], &project, &output, &CancellationToken::new())
        .await
        .expect_err("the install fails");

    assert_eq!(failed.code, code::SITE_BUILD_FAILED);
    assert_eq!(
        failed.message,
        format!("pnpm --dir {} install --frozen-lockfile: exit status: 3", project.display())
    );
    assert_eq!(
        fs::read_to_string(&calls).expect("pnpm was called").lines().count(),
        1,
        "the build did not run after the failed install"
    );
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;
#[cfg(unix)]
use std::path::Path;
#[cfg(unix)]
use std::sync::Mutex;
use std::time::Duration;

use testkit::TempDir;

use crate::{
    ClientOptions, Credentials, MAX_RETRY_JITTER_MS, RETRY_BASE_DELAYS, WindowsSignOptions, is_transient_failure, reset_directory,
    retry_delay,
};
#[cfg(unix)]
use crate::{MAX_ATTEMPTS, SignFileRequest, SignUninstallerRequest, sign_file_with_sleep, sign_uninstaller_with_sleep};

#[test]
fn credentials_read_validates_fields_and_never_leaks_token() {
    let dir = TempDir::new();
    let path = dir.path().join("credentials");
    testkit::require_error(
        Credentials::read(&path),
        &format!(
            "cannot read the signing credentials {}, which must state SERVICE_ACCOUNT_NAME and SERVICE_ACCOUNT_TOKEN",
            path.display()
        ),
    );
    fs::write(&path, "SERVICE_ACCOUNT_NAME=intellij\n").unwrap();
    testkit::require_error(
        Credentials::read(&path),
        &format!("the signing credentials {} do not state SERVICE_ACCOUNT_TOKEN", path.display()),
    );
    fs::write(&path, "SERVICE_ACCOUNT_NAME=\nSERVICE_ACCOUNT_TOKEN=\n").unwrap();
    testkit::require_error(
        Credentials::read(&path),
        "do not state SERVICE_ACCOUNT_NAME and SERVICE_ACCOUNT_TOKEN",
    );
    fs::write(&path, "SERVICE_ACCOUNT_NAME=intellij\nSERVICE_PASSWORD=secret-value\n").unwrap();
    let error = format!("{:#}", Credentials::read(&path).err().unwrap());
    assert!(
        error.contains("the unknown key SERVICE_PASSWORD") && !error.contains("secret-value"),
        "{error}"
    );
    fs::write(&path, "secret-value\n").unwrap();
    let error = format!("{:#}", Credentials::read(&path).err().unwrap());
    assert!(
        error.contains("a line that is not key=value") && !error.contains("secret-value"),
        "{error}"
    );

    fs::write(
        &path,
        "SERVICE_ACCOUNT_NAME=intellij\nSERVICE_ACCOUNT_TOKEN=super-secret-token\nSERVICE_URL=https://sign.example\n",
    )
    .unwrap();
    let credentials = Credentials::read(&path).unwrap();
    assert_eq!(credentials.name(), "intellij");
    assert_eq!(credentials.url(), Some("https://sign.example"));
    let debug = format!("{credentials:?}");
    assert!(debug.contains("intellij"), "{debug}");
    assert!(debug.contains("https://sign.example"), "{debug}");
    assert!(!debug.contains("super-secret-token"), "token leaked in Debug: {debug}");
}

#[test]
fn client_options_parses_windows_file_and_inline_extensions() {
    let dir = TempDir::new();
    let options_path = dir.path().join("sign-options.txt");
    fs::write(
        &options_path,
        "client-version=1\n\
         mac-content-type=application/x-mac-app-bin\n\
         windows-content-type=application/x-exe\n\
         windows-extension=jsign_replace=true\n\
         windows-extension=timestamp=sha256\n",
    )
    .unwrap();

    let resolved = WindowsSignOptions::File(&options_path).resolve().unwrap();
    assert_eq!(resolved.content_type, "application/x-exe");
    assert_eq!(
        resolved.extensions,
        vec![
            ("jsign_replace".to_owned(), "true".to_owned()),
            ("timestamp".to_owned(), "sha256".to_owned()),
        ]
    );
    assert_eq!(
        resolved.to_arguments(),
        vec![
            "-denoted-content-type=application/x-exe",
            "-extensions=jsign_replace=true,timestamp=sha256",
        ]
    );

    let inline = WindowsSignOptions::Inline(ClientOptions {
        content_type: "application/x-exe".to_owned(),
        extensions: Vec::new(),
    })
    .resolve()
    .unwrap();
    assert_eq!(inline.to_arguments(), vec!["-denoted-content-type=application/x-exe"]);

    testkit::require_error(ClientOptions::parse_extension("no-equals"), "name=value");
    testkit::require_error(ClientOptions::parse_extension("=value"), "non-empty");
    testkit::require_error(ClientOptions::parse_extension("key="), "non-empty");
    testkit::require_error(ClientOptions::parse_extension("key=a,b"), "comma");
    testkit::require_error(ClientOptions::parse_extension("a,b=value"), "comma");
    testkit::require_error(
        WindowsSignOptions::Inline(ClientOptions {
            content_type: "application/x-exe".to_owned(),
            extensions: vec![("a,b".to_owned(), "value".to_owned())],
        })
        .resolve(),
        "comma",
    );
}

#[test]
fn transient_failure_classifier_matches_transient_http_and_network_errors() {
    for transient in [
        "level=error msg=\"failed to login: POST https://codesign.labs.jb.gg/login returned status 502 Bad Gateway\"",
        "500 Internal Server Error",
        "502 Bad Gateway",
        "503 Service Unavailable",
        "504 Gateway Timeout",
        "504 Gateway Time-out",
        "429 Too Many Requests",
        "HTTP/1.1 502",
        "HTTP/2 503",
        "HTTP 500",
        "unexpected status code: 502",
        "status=503",
        "status_code=429",
        "statusCode: 504",
        "server returned 502",
        "response code 500",
        "<title>502</title>",
        "error — status 502",
        "read tcp 10.0.0.1:54321->10.0.0.2:443: read: connection reset by peer",
        "dial tcp 10.0.0.2:443: connect: connection refused",
        "unexpected EOF",
        "Post \"https://codesign.labs.jb.gg/login\": EOF",
        "level=error msg=\"Post https://codesign.labs.jb.gg/login: EOF\"",
        "net/http: TLS handshake timeout",
        "dial tcp 10.0.0.2:443: i/o timeout",
        "Client.Timeout exceeded while awaiting headers",
        "context deadline exceeded",
        "request timed out",
        "request timeout while signing",
        "write tcp 10.0.0.1:1234->10.0.0.2:443: broken pipe",
        "dial tcp: lookup codesign.labs.jb.gg: temporary failure in name resolution",
        "dial tcp: lookup codesign.labs.jb.gg: no such host",
        "dial tcp: lookup codesign.labs.jb.gg: server misbehaving",
        "http2: client connection lost",
        "http2: server sent GOAWAY",
        "use of closed network connection",
        "network is unreachable",
        "host is unreachable",
        "no route to host",
        "An existing connection was forcibly closed by the remote host",
    ] {
        assert!(is_transient_failure(transient), "expected transient: {transient}");
    }

    for fatal in [
        "",
        "400 Bad Request",
        "401 Unauthorized",
        "403 Forbidden",
        "404 Not Found",
        "HTTP/1.1 401",
        "status code 403",
        "the service refused the file",
        "flag provided but not defined: -unknown-flag",
        "flag provided but not defined: -timeout",
        "invalid credentials",
        "401 Unauthorized while signing /tmp/native-files-sign-502-0/lib500.dylib",
        "403 Forbidden for sqlite-jdbc-3.503.4.0.jar",
        "403 Forbidden for C:\\work\\503\\Uninstall.exe",
        "400 Bad Request: file size 504 bytes invalid",
        "404 Not Found: build 429 not found",
        "401 Unauthorized: /tmp/libtimeout.dylib",
        "401 Unauthorized: /tmp/timeout.dylib",
        "401 Unauthorized: timeout.exe",
        "401 Unauthorized: C:\\tools\\timeout.exe",
        "400 Bad Request: invalid my_timeout parameter",
        "400 Bad Request: invalid timeout_ms value",
        "400 Bad Request: invalid foo.timeout value",
        "status502",
        "error: eof_marker",
        "error—502",
    ] {
        assert!(!is_transient_failure(fatal), "expected non-transient: {fatal}");
    }
}

#[test]
fn retry_delay_adds_bounded_jitter_to_base_backoff() {
    let max_jitter = Duration::from_millis(MAX_RETRY_JITTER_MS);
    for (index, base) in RETRY_BASE_DELAYS.iter().enumerate() {
        let delay = retry_delay(index);
        assert!(
            delay >= *base && delay < *base + max_jitter,
            "retry {index} delay {delay:?} out of range [{base:?}, {:?})",
            *base + max_jitter
        );
    }
}

#[test]
fn reset_directory_creates_empty_dir_and_clears_previous_contents() {
    let dir = TempDir::new();
    let target = dir.path().join("signed");
    reset_directory(&target).unwrap();
    assert!(target.is_dir());

    fs::write(target.join("stale.tmp"), b"stale").unwrap();
    reset_directory(&target).unwrap();
    assert!(!target.join("stale.tmp").exists());
}

#[cfg(unix)]
fn write_executable_script(path: &Path, script: &str) {
    fs::write(path, script).unwrap();
    testkit::set_mode(path, 0o755);
}

#[cfg(unix)]
fn test_credentials(dir: &TempDir) -> Credentials {
    let path = dir.path().join("credentials");
    fs::write(&path, "SERVICE_ACCOUNT_NAME=intellij\nSERVICE_ACCOUNT_TOKEN=token\n").unwrap();
    Credentials::read(&path).unwrap()
}

#[cfg(unix)]
fn test_options() -> ClientOptions {
    ClientOptions {
        content_type: "application/x-exe".to_owned(),
        extensions: vec![("jsign_replace".to_owned(), "true".to_owned())],
    }
}

#[cfg(unix)]
fn assert_delay_matches_retry(delay: Duration, retry_index: usize) {
    let base = RETRY_BASE_DELAYS[retry_index];
    let max = base + Duration::from_millis(MAX_RETRY_JITTER_MS);
    assert!(
        delay >= base && delay < max,
        "retry {retry_index} delay {delay:?} out of range [{base:?}, {max:?})"
    );
}

#[cfg(unix)]
#[test]
fn sign_file_retries_after_502_cleans_signed_directory_and_returns_signed_file() {
    let dir = TempDir::new();
    let counter = dir.path().join("attempts");
    let client = dir.path().join("codesign-client");
    write_executable_script(
        &client,
        &format!(
            "#!/bin/sh\n\
             set -eu\n\
             for arg in \"$@\"; do\n\
               case \"$arg\" in\n\
                 -signed-files-dir=*) out=\"${{arg#-signed-files-dir=}}\" ;;\n\
                 -*) ;;\n\
                 *) file=\"$arg\" ;;\n\
               esac\n\
             done\n\
             count=0\n\
             if [ -f '{counter}' ]; then count=$(cat '{counter}'); fi\n\
             count=$((count + 1))\n\
             printf '%s' \"$count\" > '{counter}'\n\
             name=$(basename \"$file\")\n\
             if [ \"$count\" -eq 1 ]; then\n\
               printf 'STALE' > \"$out/stale.tmp\"\n\
               printf 'CORRUPT' > \"$out/$name\"\n\
               echo 'level=error msg=\"POST https://codesign.labs.jb.gg/login returned status 502 Bad Gateway\"' >&2\n\
               exit 1\n\
             fi\n\
             if [ -e \"$out/stale.tmp\" ] || [ -e \"$out/$name\" ]; then\n\
               echo '400 Bad Request: signed directory was not cleaned before retry' >&2\n\
               exit 1\n\
             fi\n\
             {{ cat \"$file\"; printf ' signed-attempt-2'; }} > \"$out/$name\"\n",
            counter = counter.display()
        ),
    );

    let input = dir.path().join("libfoo.dylib");
    fs::write(&input, b"payload").unwrap();
    let credentials = test_credentials(&dir);
    let options = test_options();
    let delays = Mutex::new(Vec::new());
    let work_dir = dir.path().join("work");
    let signed = sign_file_with_sleep(
        &SignFileRequest {
            client: &client,
            options: &options,
            credentials: Some(&credentials),
            work_dir: &work_dir,
            file: &input,
        },
        &|delay| delays.lock().unwrap().push(delay),
    )
    .unwrap();

    assert_eq!(fs::read(&signed).unwrap(), b"payload signed-attempt-2");
    assert_eq!(fs::read_to_string(&counter).unwrap(), "2");
    let recorded = delays.into_inner().unwrap();
    assert_eq!(recorded.len(), 1);
    assert_delay_matches_retry(recorded[0], 0);
}

#[cfg(unix)]
#[test]
fn sign_file_fails_fast_on_401_unauthorized() {
    let dir = TempDir::new();
    let counter = dir.path().join("attempts");
    let client = dir.path().join("codesign-client");
    write_executable_script(
        &client,
        &format!(
            "#!/bin/sh\n\
             set -eu\n\
             count=0\n\
             if [ -f '{counter}' ]; then count=$(cat '{counter}'); fi\n\
             count=$((count + 1))\n\
             printf '%s' \"$count\" > '{counter}'\n\
             echo 'level=error msg=\"POST https://codesign.labs.jb.gg/login returned status 401 Unauthorized\"' >&2\n\
             exit 1\n",
            counter = counter.display()
        ),
    );

    let input = dir.path().join("installer.exe");
    fs::write(&input, b"data").unwrap();
    let credentials = test_credentials(&dir);
    let options = test_options();
    let delays = Mutex::new(Vec::new());
    let error = sign_file_with_sleep(
        &SignFileRequest {
            client: &client,
            options: &options,
            credentials: Some(&credentials),
            work_dir: &dir.path().join("work"),
            file: &input,
        },
        &|delay| delays.lock().unwrap().push(delay),
    )
    .unwrap_err();

    let message = format!("{error:#}");
    assert!(
        message.contains("the signing client exited with") && message.contains("401 Unauthorized"),
        "{message}"
    );
    assert!(!message.contains("after "), "{message}");
    assert_eq!(fs::read_to_string(&counter).unwrap(), "1");
    assert_eq!(delays.into_inner().unwrap().as_slice(), &[]);
}

#[cfg(unix)]
#[test]
fn sign_file_exhausts_max_attempts_and_reports_diagnostics() {
    let dir = TempDir::new();
    let counter = dir.path().join("attempts");
    let client = dir.path().join("codesign-client");
    write_executable_script(
        &client,
        &format!(
            "#!/bin/sh\n\
             set -eu\n\
             count=0\n\
             if [ -f '{counter}' ]; then count=$(cat '{counter}'); fi\n\
             count=$((count + 1))\n\
             printf '%s' \"$count\" > '{counter}'\n\
             echo \"attempt $count: 503 Service Unavailable\" >&2\n\
             exit 1\n",
            counter = counter.display()
        ),
    );

    let input = dir.path().join("installer.exe");
    fs::write(&input, b"data").unwrap();
    let credentials = test_credentials(&dir);
    let options = test_options();
    let delays = Mutex::new(Vec::new());
    let error = sign_file_with_sleep(
        &SignFileRequest {
            client: &client,
            options: &options,
            credentials: Some(&credentials),
            work_dir: &dir.path().join("work"),
            file: &input,
        },
        &|delay| delays.lock().unwrap().push(delay),
    )
    .unwrap_err();

    let message = format!("{error:#}");
    assert!(
        message.contains(&format!("after {MAX_ATTEMPTS} attempts"))
            && message.contains(&format!("attempt {MAX_ATTEMPTS}: 503 Service Unavailable")),
        "{message}"
    );
    assert_eq!(fs::read_to_string(&counter).unwrap(), MAX_ATTEMPTS.to_string());
    let recorded = delays.into_inner().unwrap();
    assert_eq!(recorded.len(), RETRY_BASE_DELAYS.len());
    for (index, delay) in recorded.into_iter().enumerate() {
        assert_delay_matches_retry(delay, index);
    }
}

#[cfg(unix)]
#[test]
fn sign_file_inherits_environment_when_credentials_are_omitted() {
    let dir = TempDir::new();
    let client = dir.path().join("codesign-client");
    let args_log = dir.path().join("args.log");
    write_executable_script(
        &client,
        &format!(
            "#!/bin/sh\n\
             set -eu\n\
             printf '%s\\n' \"$@\" > '{args}'\n\
             for arg in \"$@\"; do\n\
               case \"$arg\" in\n\
                 -signed-files-dir=*) out=\"${{arg#-signed-files-dir=}}\" ;;\n\
                 -*) ;;\n\
                 *) file=\"$arg\" ;;\n\
               esac\n\
             done\n\
             printf 'INHERITED:' > \"$out/$(basename \"$file\")\"\n\
             cat \"$file\" >> \"$out/$(basename \"$file\")\"\n",
            args = args_log.display()
        ),
    );

    let input = dir.path().join("Uninstall.exe");
    fs::write(&input, b"RAW").unwrap();
    let options = test_options();
    let signed = sign_file_with_sleep(
        &SignFileRequest {
            client: &client,
            options: &options,
            credentials: None,
            work_dir: &dir.path().join("work"),
            file: &input,
        },
        &|_| {},
    )
    .unwrap();

    assert_eq!(fs::read(&signed).unwrap(), b"INHERITED:RAW");
    let recorded = fs::read_to_string(&args_log).unwrap();
    assert!(!recorded.contains("-server-url="), "{recorded}");
}

#[cfg(unix)]
#[test]
fn sign_uninstaller_moves_signs_with_retry_copies_out_and_restores_target() {
    let dir = TempDir::new();
    let counter = dir.path().join("attempts");
    let args_log = dir.path().join("args.log");
    let client = dir.path().join("codesign-client");
    write_executable_script(
        &client,
        &format!(
            "#!/bin/sh\n\
             set -eu\n\
             [ \"$SERVICE_ACCOUNT_NAME\" = 'intellij' ]\n\
             [ \"$SERVICE_ACCOUNT_TOKEN\" = 'token' ]\n\
             printf '%s\\n' \"$@\" > '{args}'\n\
             for arg in \"$@\"; do\n\
               case \"$arg\" in\n\
                 -signed-files-dir=*) out=\"${{arg#-signed-files-dir=}}\" ;;\n\
                 -*) ;;\n\
                 *) file=\"$arg\" ;;\n\
               esac\n\
             done\n\
             count=0\n\
             if [ -f '{counter}' ]; then count=$(cat '{counter}'); fi\n\
             count=$((count + 1))\n\
             printf '%s' \"$count\" > '{counter}'\n\
             name=$(basename \"$file\")\n\
             [ \"$name\" = 'Uninstall.exe' ]\n\
             if [ \"$count\" -eq 1 ]; then\n\
               echo 'HTTP/1.1 503 Service Unavailable' >&2\n\
               exit 1\n\
             fi\n\
             printf 'SIGNED:' > \"$out/$name\"\n\
             cat \"$file\" >> \"$out/$name\"\n",
            args = args_log.display(),
            counter = counter.display()
        ),
    );

    let creds_path = dir.path().join("creds.txt");
    fs::write(
        &creds_path,
        "SERVICE_ACCOUNT_NAME=intellij\nSERVICE_ACCOUNT_TOKEN=token\nSERVICE_URL=https://sign.example\n",
    )
    .unwrap();
    let options_path = dir.path().join("sign-options.txt");
    fs::write(
        &options_path,
        "windows-content-type=application/x-exe\nwindows-extension=jsign_replace=true\n",
    )
    .unwrap();

    let target = dir.path().join("tmp-uninst-123.exe");
    fs::write(&target, b"UNINST-RAW").unwrap();
    let copy_out = dir.path().join("out/Uninstall-GO-amd64.exe");
    let work_dir = dir.path().join("work");
    let delays = Mutex::new(Vec::new());

    sign_uninstaller_with_sleep(
        &SignUninstallerRequest {
            target: &target,
            copy_out: &copy_out,
            work_dir: &work_dir,
            client: &client,
            options: WindowsSignOptions::File(&options_path),
            credentials: Some(&creds_path),
        },
        &|delay| delays.lock().unwrap().push(delay),
    )
    .unwrap();

    assert_eq!(fs::read(&target).unwrap(), b"SIGNED:UNINST-RAW");
    assert_eq!(fs::read(&copy_out).unwrap(), b"SIGNED:UNINST-RAW");
    assert_eq!(fs::read_to_string(&counter).unwrap(), "2");
    assert!(!work_dir.join("Uninstall.exe").exists());
    let recorded_args = fs::read_to_string(&args_log).unwrap();
    assert!(recorded_args.contains("-server-url=https://sign.example"), "{recorded_args}");
    assert!(recorded_args.contains("-denoted-content-type=application/x-exe"), "{recorded_args}");
    assert!(recorded_args.contains("-extensions=jsign_replace=true"), "{recorded_args}");
    let recorded_delays = delays.into_inner().unwrap();
    assert_eq!(recorded_delays.len(), 1);
    assert_delay_matches_retry(recorded_delays[0], 0);
}

#[cfg(unix)]
#[test]
fn sign_uninstaller_removes_target_before_signing_so_nsis_fails_on_error() {
    let dir = TempDir::new();
    let client = dir.path().join("codesign-client");
    write_executable_script(
        &client,
        "#!/bin/sh\n\
         echo 'HTTP/1.1 401 Unauthorized' >&2\n\
         exit 1\n",
    );

    let target = dir.path().join("tmp-uninst.exe");
    fs::write(&target, b"UNINST-RAW").unwrap();
    let copy_out = dir.path().join("out/Uninstall.exe");

    let error = sign_uninstaller_with_sleep(
        &SignUninstallerRequest {
            target: &target,
            copy_out: &copy_out,
            work_dir: &dir.path().join("work"),
            client: &client,
            options: WindowsSignOptions::Inline(test_options()),
            credentials: None,
        },
        &|_| {},
    )
    .unwrap_err();

    let message = format!("{error:#}");
    assert!(message.contains("401 Unauthorized"), "{message}");
    assert!(!target.exists(), "target must be moved away before signing");
    assert!(!copy_out.exists(), "copy_out must not be written on signing failure");
}

#[cfg(unix)]
#[test]
fn sign_uninstaller_preserves_target_when_target_equals_staged_path() {
    let dir = TempDir::new();
    let client = dir.path().join("codesign-client");
    write_executable_script(
        &client,
        "#!/bin/sh\n\
         set -eu\n\
         for arg in \"$@\"; do\n\
           case \"$arg\" in\n\
             -signed-files-dir=*) out=\"${arg#-signed-files-dir=}\" ;;\n\
             -*) ;;\n\
             *) file=\"$arg\" ;;\n\
           esac\n\
         done\n\
         printf 'SIGNED:' > \"$out/$(basename \"$file\")\"\n\
         cat \"$file\" >> \"$out/$(basename \"$file\")\"\n",
    );

    let work_dir = dir.path().join("work");
    fs::create_dir_all(&work_dir).unwrap();
    let target = work_dir.join("Uninstall.exe");
    fs::write(&target, b"UNINST-RAW").unwrap();
    let copy_out = dir.path().join("out/Uninstall.exe");

    sign_uninstaller_with_sleep(
        &SignUninstallerRequest {
            target: &target,
            copy_out: &copy_out,
            work_dir: &work_dir,
            client: &client,
            options: WindowsSignOptions::Inline(test_options()),
            credentials: None,
        },
        &|_| {},
    )
    .unwrap();

    assert_eq!(fs::read(&target).unwrap(), b"SIGNED:UNINST-RAW");
    assert_eq!(fs::read(&copy_out).unwrap(), b"SIGNED:UNINST-RAW");
}

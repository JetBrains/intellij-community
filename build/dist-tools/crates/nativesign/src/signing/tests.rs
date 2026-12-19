// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

#[cfg(unix)]
use std::borrow::Cow;
use std::fs;
use std::io::Read as _;
#[cfg(unix)]
use std::path::PathBuf;
#[cfg(unix)]
use std::sync::Mutex;
use std::time::Duration;

use flate2::read::GzDecoder;
#[cfg(unix)]
use jarpack::NativeFile;
use testkit::TempDir;
#[cfg(unix)]
use testkit::native::{MH_DYLIB, MachOSignature, mac_signature, mach_o};

#[cfg(unix)]
use crate::PlannedFile;
use crate::signing::{
    Credentials, MAX_RETRY_JITTER_MS, RETRY_BASE_DELAYS, base64, encode_file_extension, is_transient_client_failure, retry_delay,
};
#[cfg(unix)]
use crate::signing::{MAX_CONCURRENT_SIGNINGS, SignPolicy, Signing, sign_one_with_sleep, sign_with_policy_with_sleep};
#[cfg(unix)]
use crate::test_support::options_text;

#[test]
fn base64_is_the_standard_alphabet_with_padding() {
    for (bytes, text) in [
        (&b""[..], ""),
        (b"f", "Zg=="),
        (b"fo", "Zm8="),
        (b"foo", "Zm9v"),
        (b"foob", "Zm9vYg=="),
        (b"fooba", "Zm9vYmE="),
        (b"foobar", "Zm9vYmFy"),
        (b"\xfb\xff\xfe", "+//+"),
    ] {
        assert_eq!(base64(bytes), text, "{bytes:?}");
    }
}

#[test]
fn a_file_extension_is_the_base64_text_of_the_gzip_bytes() {
    let dir = TempDir::new();
    let entitlements = dir.path().join("entitlements.xml");
    fs::write(&entitlements, "<plist version=\"1.0\"/>\n").unwrap();
    let text = encode_file_extension(&entitlements).unwrap();
    assert_eq!(encode_file_extension(&entitlements).unwrap(), text, "the encoding is deterministic");
    let gzip = decode_base64(&text);
    let mut content = String::new();
    GzDecoder::new(gzip.as_slice()).read_to_string(&mut content).unwrap();
    assert_eq!(content, "<plist version=\"1.0\"/>\n");
}

fn decode_base64(text: &str) -> Vec<u8> {
    const ALPHABET: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut bits = 0_u32;
    let mut count = 0;
    let mut bytes = Vec::new();
    for symbol in text.bytes().filter(|symbol| *symbol != b'=') {
        let value = u32::try_from(ALPHABET.iter().position(|letter| *letter == symbol).unwrap()).unwrap();
        bits = bits << 6 | value;
        count += 6;
        if count >= 8 {
            count -= 8;
            bytes.push(u8::try_from(bits >> count & 0xff).unwrap());
        }
    }
    bytes
}

#[test]
fn the_credentials_name_what_is_missing_and_never_a_value() {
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
        "SERVICE_ACCOUNT_NAME=intellij\nSERVICE_ACCOUNT_TOKEN=token\nSERVICE_URL=https://sign.example\n",
    )
    .unwrap();
    let credentials = Credentials::read(&path).unwrap();
    assert_eq!(
        (credentials.name.as_str(), credentials.token.as_str(), credentials.url.as_deref()),
        ("intellij", "token", Some("https://sign.example"))
    );
}

#[test]
fn transient_client_failure_classifier_matches_transient_http_and_network_errors() {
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
        "write tcp 10.0.0.1:1234->10.0.0.2:443: broken pipe",
        "dial tcp: lookup codesign.labs.jb.gg: temporary failure in name resolution",
        "dial tcp: lookup codesign.labs.jb.gg: no such host",
        "dial tcp: lookup codesign.labs.jb.gg: server misbehaving",
        "http2: client connection lost",
        "http2: server sent GOAWAY",
    ] {
        assert!(is_transient_client_failure(transient), "expected transient: {transient}");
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
        "invalid credentials",
        "401 Unauthorized while signing /tmp/native-files-sign-502-0/lib500.dylib",
        "403 Forbidden for sqlite-jdbc-3.503.4.0.jar",
        "400 Bad Request: file size 504 bytes invalid",
        "404 Not Found: build 429 not found",
        "401 Unauthorized: /tmp/libtimeout.dylib",
        "401 Unauthorized: /tmp/timeout.dylib",
        "error: eof_marker",
        "error—502",
    ] {
        assert!(!is_transient_client_failure(fatal), "expected non-transient: {fatal}");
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

#[cfg(unix)]
fn write_executable_script(path: &std::path::Path, script: &str) {
    fs::write(path, script).unwrap();
    testkit::set_mode(path, 0o755);
}

#[cfg(unix)]
fn test_credentials() -> Credentials {
    Credentials {
        name: "intellij".to_owned(),
        token: "token".to_owned(),
        url: None,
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
fn sign_one_retries_after_502_cleans_signed_directory_and_returns_signed_bytes() {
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

    let delays = Mutex::new(Vec::new());
    let work_dir = dir.path().join("work");
    let result = sign_one_with_sleep(
        &client,
        &test_credentials(),
        &["-denoted-content-type=application/x-mac-app-bin".to_owned()],
        &work_dir,
        "bin/libfoo.dylib",
        b"payload",
        &|delay| delays.lock().unwrap().push(delay),
    )
    .unwrap();

    assert_eq!(result, b"payload signed-attempt-2");
    assert_eq!(fs::read_to_string(&counter).unwrap(), "2");
    let recorded = delays.into_inner().unwrap();
    assert_eq!(recorded.len(), 1);
    assert_delay_matches_retry(recorded[0], 0);
}

#[cfg(unix)]
#[test]
fn sign_one_retries_after_503_service_unavailable() {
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
             if [ \"$count\" -eq 1 ]; then\n\
               echo 'HTTP/1.1 503 Service Unavailable' >&2\n\
               exit 1\n\
             fi\n\
             {{ cat \"$file\"; printf ' signed-ok'; }} > \"$out/$(basename \"$file\")\"\n",
            counter = counter.display()
        ),
    );

    let delays = Mutex::new(Vec::new());
    let work_dir = dir.path().join("work");
    let result = sign_one_with_sleep(
        &client,
        &test_credentials(),
        &["-denoted-content-type=application/x-mac-app-bin".to_owned()],
        &work_dir,
        "bin/libbar.dylib",
        b"data",
        &|delay| delays.lock().unwrap().push(delay),
    )
    .unwrap();

    assert_eq!(result, b"data signed-ok");
    assert_eq!(fs::read_to_string(&counter).unwrap(), "2");
    let recorded = delays.into_inner().unwrap();
    assert_eq!(recorded.len(), 1);
    assert_delay_matches_retry(recorded[0], 0);
}

#[cfg(unix)]
#[test]
fn sign_one_fails_fast_on_401_unauthorized() {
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

    let delays = Mutex::new(Vec::new());
    let work_dir = dir.path().join("work");
    let error = sign_one_with_sleep(
        &client,
        &test_credentials(),
        &["-denoted-content-type=application/x-mac-app-bin".to_owned()],
        &work_dir,
        "bin/libauth.dylib",
        b"data",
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
fn sign_one_exhausts_four_attempts_and_reports_client_diagnostics() {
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

    let delays = Mutex::new(Vec::new());
    let work_dir = dir.path().join("work");
    let error = sign_one_with_sleep(
        &client,
        &test_credentials(),
        &["-denoted-content-type=application/x-mac-app-bin".to_owned()],
        &work_dir,
        "bin/libfail.dylib",
        b"data",
        &|delay| delays.lock().unwrap().push(delay),
    )
    .unwrap_err();

    let message = format!("{error:#}");
    assert!(
        message.contains("after 4 attempts") && message.contains("attempt 4: 503 Service Unavailable"),
        "{message}"
    );
    assert_eq!(fs::read_to_string(&counter).unwrap(), "4");
    let recorded = delays.into_inner().unwrap();
    assert_eq!(recorded.len(), 3);
    for (index, delay) in recorded.into_iter().enumerate() {
        assert_delay_matches_retry(delay, index);
    }
}

#[cfg(unix)]
fn write_signing_config(dir: &TempDir, client: PathBuf) -> Signing {
    let entitlements = dir.path().join("entitlements.xml");
    fs::write(&entitlements, "<plist/>\n").unwrap();
    let options = dir.path().join("options.txt");
    fs::write(&options, options_text(&entitlements)).unwrap();
    let credentials = dir.path().join("credentials");
    fs::write(&credentials, "SERVICE_ACCOUNT_NAME=intellij\nSERVICE_ACCOUNT_TOKEN=token\n").unwrap();
    Signing {
        client,
        options,
        credentials,
        signed_files: dir.path().join("signed.txt"),
    }
}

#[cfg(unix)]
fn planned_file(relative_path: String, data: Vec<u8>) -> PlannedFile<'static> {
    PlannedFile {
        file: NativeFile {
            entry_name: relative_path.clone(),
            relative_path,
            mode: 0o644,
        },
        data: Cow::Owned(data),
    }
}

#[cfg(unix)]
#[test]
fn sign_with_policy_limits_concurrency_and_preserves_order() {
    let dir = TempDir::new();
    let state_dir = dir.path().join("state");
    fs::create_dir_all(&state_dir).unwrap();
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
             lock_dir='{state}/lock'\n\
             acquire() {{\n\
               while ! mkdir \"$lock_dir\" 2>/dev/null; do\n\
                 sleep 0.005\n\
               done\n\
             }}\n\
             release() {{\n\
               rmdir \"$lock_dir\"\n\
             }}\n\
             acquire\n\
             active=0\n\
             if [ -f '{state}/active' ]; then active=$(cat '{state}/active'); fi\n\
             active=$((active + 1))\n\
             printf '%s' \"$active\" > '{state}/active'\n\
             peak=0\n\
             if [ -f '{state}/peak' ]; then peak=$(cat '{state}/peak'); fi\n\
             if [ \"$active\" -gt \"$peak\" ]; then printf '%s' \"$active\" > '{state}/peak'; fi\n\
             release\n\
             sleep 0.05\n\
             name=$(basename \"$file\")\n\
             {{ cat \"$file\"; printf ':%s' \"$name\"; }} > \"$out/$name\"\n\
             acquire\n\
             active=$(cat '{state}/active')\n\
             active=$((active - 1))\n\
             printf '%s' \"$active\" > '{state}/active'\n\
             release\n",
            state = state_dir.display()
        ),
    );

    let unsigned = mach_o(MH_DYLIB, &MachOSignature::AdHoc);
    let presigned = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
    let mut files = Vec::new();
    let mut expected_signed = Vec::new();
    for index in 0..16 {
        if index == 4 || index == 11 {
            files.push(planned_file(format!("bin/presigned-{index:02}.dylib"), presigned.clone()));
        }
        let path = format!("bin/file-{index:02}.dylib");
        expected_signed.push(path.clone());
        files.push(planned_file(path, unsigned.clone()));
    }

    let signing = write_signing_config(&dir, client);
    let signed = sign_with_policy_with_sleep(&mut files, &signing, SignPolicy::default(), &|_| {}).unwrap();

    assert_eq!(signed, expected_signed);
    let peak: usize = fs::read_to_string(state_dir.join("peak")).unwrap().parse().unwrap();
    let active: usize = fs::read_to_string(state_dir.join("active")).unwrap().parse().unwrap();
    assert_eq!(active, 0);
    assert!(
        (2..=MAX_CONCURRENT_SIGNINGS).contains(&peak),
        "peak concurrency {peak} should be in 2..={MAX_CONCURRENT_SIGNINGS}"
    );

    for planned in &files {
        let name = planned.file.relative_path.rsplit('/').next().unwrap();
        if name.starts_with("presigned-") {
            assert_eq!(planned.data.as_ref(), presigned.as_slice());
        } else {
            let mut expected = unsigned.clone();
            expected.extend_from_slice(format!(":{name}").as_bytes());
            assert_eq!(planned.data.as_ref(), expected.as_slice(), "mismatched bytes for {name}");
        }
    }
}

#[cfg(unix)]
#[test]
fn sign_with_policy_reports_worker_failure_without_mutating_files() {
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
         name=$(basename \"$file\")\n\
         if [ \"$name\" = 'file-02.dylib' ]; then\n\
           echo 'HTTP/1.1 401 Unauthorized' >&2\n\
           exit 1\n\
         fi\n\
         { cat \"$file\"; printf ':ok'; } > \"$out/$name\"\n",
    );

    let unsigned = mach_o(MH_DYLIB, &MachOSignature::AdHoc);
    let mut files: Vec<_> = (0..10)
        .map(|index| planned_file(format!("bin/file-{index:02}.dylib"), unsigned.clone()))
        .collect();

    let signing = write_signing_config(&dir, client);
    let error = sign_with_policy_with_sleep(&mut files, &signing, SignPolicy::default(), &|_| {}).unwrap_err();

    let message = format!("{error:#}");
    assert!(
        message.contains("cannot sign bin/file-02.dylib") && message.contains("401 Unauthorized"),
        "{message}"
    );
    for planned in &files {
        assert_eq!(planned.data.as_ref(), unsigned.as_slice());
    }
}

use std::time::Duration;

use aws_lc_rs::signature::{ECDSA_P256_SHA256_FIXED, KeyPair as _, UnparsedPublicKey};
use base64::Engine as _;
use base64::prelude::BASE64_URL_SAFE_NO_PAD;
use serde_json::{Value, json};

use super::ApiKey;
use crate::test_support::private_key;

fn read(text: &str) -> anyhow::Result<ApiKey> {
    let dir = testkit::TempDir::new();
    let path = dir.path().join("apple");
    testkit::write_file(&path, text);
    ApiKey::read(&path)
}

fn decode(part: &str) -> Value {
    serde_json::from_slice(&BASE64_URL_SAFE_NO_PAD.decode(part).unwrap()).unwrap()
}

#[test]
fn a_token_states_the_key_and_has_its_signature() {
    let key = read(&format!(
        "APPLE_ISSUER_ID=issuer-1\nAPPLE_KEY_ID=key-1\nAPPLE_PRIVATE_KEY={}\n",
        private_key()
    ))
    .unwrap();
    let token = key.token(Duration::from_secs(1000)).unwrap();
    let [header, payload, signature] = token.split('.').collect::<Vec<_>>().try_into().unwrap();
    assert_eq!(decode(header), json!({"alg": "ES256", "kid": "key-1", "typ": "JWT"}));
    assert_eq!(
        decode(payload),
        json!({"iss": "issuer-1", "iat": 1000, "exp": 1600, "aud": "appstoreconnect-v1"})
    );
    let public_key = UnparsedPublicKey::new(&ECDSA_P256_SHA256_FIXED, key.key_pair.public_key().as_ref());
    let content = format!("{header}.{payload}");
    public_key
        .verify(content.as_bytes(), &BASE64_URL_SAFE_NO_PAD.decode(signature).unwrap())
        .unwrap();
}

/// A build script joins the lines of the `.p8` file, because the credentials file has one line for each key.
#[test]
fn a_private_key_can_have_the_markers_of_its_file() {
    let key = private_key();
    let (first, second) = key.split_at(64);
    for key in [
        format!("-----BEGIN PRIVATE KEY-----{first}{second}-----END PRIVATE KEY-----"),
        format!("-----BEGIN PRIVATE KEY----- {first} {second} -----END PRIVATE KEY-----"),
    ] {
        read(&format!("APPLE_ISSUER_ID=i\nAPPLE_KEY_ID=k\nAPPLE_PRIVATE_KEY={key}\n"))
            .map(drop)
            .unwrap();
    }
}

#[test]
fn wrong_credentials_are_refused_without_their_values() {
    for (text, message) in [
        ("APPLE_KEY_ID=k\nAPPLE_PRIVATE_KEY=secret\n", "do not state APPLE_ISSUER_ID"),
        (
            "APPLE_ISSUER_ID=i\nAPPLE_KEY_ID=\nAPPLE_PRIVATE_KEY=secret\n",
            "do not state APPLE_KEY_ID",
        ),
        ("APPLE_ISSUER_ID=i\nAPPLE_KEY_ID=k\n", "do not state APPLE_PRIVATE_KEY"),
        (
            "APPLE_ISSUER_ID=i\nAPPLE_KEY_ID=k\nAPPLE_PRIVATE_KEY=secret\n",
            "APPLE_PRIVATE_KEY is not a PKCS#8 key of the curve P-256",
        ),
        ("APPLE_PRIVATE_KEY=a\nsecret\n", "hold a line that is not key=value"),
        ("OTHER=secret\n", "state the unknown key OTHER"),
    ] {
        let Err(error) = read(text) else { panic!("{text} is accepted") };
        let error = format!("{error:#}");
        assert!(error.contains(message), "{error}");
        assert!(!error.contains("secret"), "{error}");
    }
}

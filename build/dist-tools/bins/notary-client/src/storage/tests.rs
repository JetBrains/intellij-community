use std::time::Duration;

use super::{UploadLocation, date_time};

const SHA256: &str = "2c26b46b68ffc68ff99b453c1d30413413422d706483bfa0f98a5e886266e7ae";

fn location(bucket: &str) -> UploadLocation {
    UploadLocation {
        aws_access_key_id: "AKIDEXAMPLE".to_owned(),
        aws_secret_access_key: "secret/key".to_owned(),
        aws_session_token: "session+token==".to_owned(),
        bucket: bucket.to_owned(),
        object: "prod/a+b c/id-1".to_owned(),
    }
}

/// `S3SigV4Auth` of botocore gave the signature for the same request.
#[test]
fn the_upload_has_the_signature_of_the_aws_client() {
    let now = Duration::from_secs(1_772_323_199);
    let request = location("notary-submissions-prod").upload_request(None, SHA256, now).unwrap();
    assert_eq!(
        request.url,
        "https://notary-submissions-prod.s3.us-west-2.amazonaws.com/prod/a%2Bb%20c/id-1"
    );
    let authorization = "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20260228/us-west-2/s3/aws4_request, \
        SignedHeaders=host;x-amz-content-sha256;x-amz-date;x-amz-security-token, \
        Signature=6efd7001d7515d72dab9f684a43a81866b2556188d7b2558286f2f15bab5aa43";
    let headers = [
        ("x-amz-content-sha256", SHA256),
        ("x-amz-date", "20260228T235959Z"),
        ("x-amz-security-token", "session+token=="),
        ("authorization", authorization),
    ];
    assert_eq!(request.headers, headers.map(|(name, value)| (name, value.to_owned())));
}

#[test]
fn a_bucket_that_changes_the_host_is_refused() {
    for bucket in ["", "a.b", "evil/", "evil.example#"] {
        let result = location(bucket).upload_request(None, SHA256, Duration::ZERO);
        testkit::require_error(result.map(drop), &format!("the notary service returned the bucket {bucket:?}"));
    }
}

#[test]
fn a_date_is_the_utc_date() {
    for (seconds, text) in [
        (0, "19700101T000000Z"),
        (1_772_323_199, "20260228T235959Z"),
        (1_835_395_201, "20280229T000001Z"),
        (1_798_678_923, "20261231T010203Z"),
        (4_107_587_400, "21000301T123000Z"),
    ] {
        assert_eq!(date_time(Duration::from_secs(seconds)), text);
    }
}

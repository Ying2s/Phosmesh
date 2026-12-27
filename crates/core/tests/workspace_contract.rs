/* Behavior Contract: workspace identity/version boundary; owner: dian-core; P0.
Explicit creation generates identity. Parsing never invents identity or accepts unknown schemas.
*/
use dian_core::{Error, WorkspaceManifest};
type TestResult = Result<(), Box<dyn std::error::Error>>;

#[test]
fn workspace_identity_survives_round_trip() -> TestResult {
    let manifest = WorkspaceManifest::new();
    assert_eq!(WorkspaceManifest::parse(&manifest.render()?)?, manifest);
    assert_eq!(manifest.schema(), 1);
    assert_ne!(manifest.id(), WorkspaceManifest::new().id());
    Ok(())
}

#[test]
fn workspace_future_schema_missing_nil_duplicate_and_unknown_fields_fail() -> TestResult {
    let manifest = WorkspaceManifest::new();
    let id = manifest.id();
    assert!(matches!(
        WorkspaceManifest::parse(&format!("{{\"schema\":2,\"id\":\"{id}\"}}")),
        Err(Error::Schema(2))
    ));
    for source in [
        "{}".to_owned(),
        "{\"schema\":1,\"id\":\"00000000-0000-0000-0000-000000000000\"}".into(),
        format!("{{\"schema\":1,\"schema\":1,\"id\":\"{id}\"}}"),
        format!("{{\"schema\":1,\"id\":\"{id}\",\"future\":true}}"),
    ] {
        assert!(WorkspaceManifest::parse(&source).is_err(), "{source}");
    }
    Ok(())
}

#[test]
fn manifest_budget_accepts_exactly_4096_bytes_and_rejects_the_next_byte() -> TestResult {
    let mut source = WorkspaceManifest::new().render()?;
    source.push_str(&" ".repeat(4096 - source.len()));
    assert!(WorkspaceManifest::parse(&source).is_ok());
    source.push(' ');
    assert!(matches!(
        WorkspaceManifest::parse(&source),
        Err(Error::Limit(4096))
    ));
    Ok(())
}

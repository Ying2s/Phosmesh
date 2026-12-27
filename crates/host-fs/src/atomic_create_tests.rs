//! Exercise the actual exclusive publication primitive, including the race outcome that
//! cannot be reached deterministically by scheduling a second writer between two syscalls.
use super::{Error, create_document_link};
use dian_core::OperationId;
use std::{fs, io, path::Path};

type TestResult = Result<(), Box<dyn std::error::Error>>;

fn with_directory(test: impl FnOnce(&Path) -> TestResult) -> TestResult {
    let root = std::env::temp_dir().join(format!("dian-atomic-create-{}", OperationId::new()));
    fs::create_dir(&root)?;
    let result = test(&root);
    let cleanup = fs::remove_dir_all(root);
    result?;
    cleanup?;
    Ok(())
}

#[test]
fn existing_destination_survives_exclusive_creation() -> TestResult {
    with_directory(|root| {
        let source = root.join("prepared");
        let destination = root.join("document");
        fs::write(&source, "proposed")?;
        fs::write(&destination, "external")?;
        assert!(!create_document_link(&source, &destination)?);
        assert_eq!(fs::read_to_string(&destination)?, "external");
        assert_eq!(fs::read_to_string(&source)?, "proposed");
        fs::remove_file(&destination)?;
        assert!(create_document_link(&source, &destination)?);
        assert_eq!(fs::read_to_string(destination)?, "proposed");
        Ok(())
    })
}

#[test]
fn missing_source_is_a_storage_failure_and_never_a_concurrent_edit() -> TestResult {
    with_directory(|root| {
        let destination = root.join("document");
        assert!(
            matches!(create_document_link(&root.join("missing"), &destination), Err(Error::Io { source, .. }) if source.kind() == io::ErrorKind::NotFound)
        );
        assert!(!destination.exists());
        Ok(())
    })
}

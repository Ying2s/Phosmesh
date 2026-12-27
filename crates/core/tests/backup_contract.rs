/* Byte-preserving backups reject unsafe/colliding paths, changed content and unknown formats.
A checked archive is integrity evidence, not proof that archived documents/journals are healthy. */
use dian_core::*;
type TestResult = std::result::Result<(), Box<dyn std::error::Error>>;
fn entries(
    manifest: &WorkspaceManifest,
) -> std::result::Result<Vec<BackupEntry>, Box<dyn std::error::Error>> {
    Ok(vec![
        BackupEntry::directory(".dian")?,
        BackupEntry::file(".dian/workspace.json", manifest.render()?.into_bytes())?,
    ])
}
#[test]
fn binary_files_empty_files_directories_and_raw_recovery_records_roundtrip_exactly() -> TestResult {
    let manifest = WorkspaceManifest::new();
    let mut files = entries(&manifest)?;
    let all_bytes: Vec<u8> = (0..=255).collect();
    files.extend([
        BackupEntry::directory("empty")?,
        BackupEntry::file("binary.bin", all_bytes.clone())?,
        BackupEntry::file("empty.md", vec![])?,
        BackupEntry::file(
            ".dian/pending.jsonl",
            b"damaged journal retained verbatim\xff".to_vec(),
        )?,
    ]);
    let backup = WorkspaceBackup::new(manifest.id(), files)?;
    let restored = WorkspaceBackup::parse(&backup.render()?)?;
    assert_eq!(restored, backup);
    assert_eq!(
        restored
            .entries()
            .find(|e| e.path() == "binary.bin")
            .and_then(BackupEntry::contents),
        Some(all_bytes.as_slice())
    );
    assert_eq!(
        restored
            .entries()
            .find(|e| e.path() == "empty.md")
            .and_then(BackupEntry::contents),
        Some([].as_slice())
    );
    assert!(
        restored
            .entries()
            .find(|e| e.path() == "empty")
            .ok_or("missing directory")?
            .contents()
            .is_none()
    );
    Ok(())
}
#[test]
fn byte_tampering_bad_hex_and_unknown_wire_versions_or_fields_are_rejected() -> TestResult {
    let manifest = WorkspaceManifest::new();
    let backup = WorkspaceBackup::new(manifest.id(), entries(&manifest)?)?;
    let source = backup.render()?;
    let mut value: serde_json::Value = serde_json::from_str(&source)?;
    value["schema"] = 2.into();
    assert!(matches!(
        WorkspaceBackup::parse(&value.to_string()),
        Err(BackupError::Core(Error::Schema(2)))
    ));
    value["schema"] = 1.into();
    value["extra"] = true.into();
    assert!(WorkspaceBackup::parse(&value.to_string()).is_err());
    for hex in ["00", "0", "zz", "FF"] {
        let mut value: serde_json::Value = serde_json::from_str(&source)?;
        value["entries"][1]["hex"] = hex.into();
        assert!(WorkspaceBackup::parse(&value.to_string()).is_err());
    }
    let mut value: serde_json::Value = serde_json::from_str(&source)?;
    value["entries"][1]["sha256"] = "0".repeat(64).into();
    assert!(matches!(
        WorkspaceBackup::parse(&value.to_string()),
        Err(BackupError::Checksum(_))
    ));
    assert!(WorkspaceBackup::parse(&format!("{{\"schema\":1,{}", &source[1..])).is_err());
    Ok(())
}
#[test]
fn duplicate_paths_and_case_collisions_cannot_overwrite_entries() -> TestResult {
    let manifest = WorkspaceManifest::new();
    for pair in [["note.md", "note.md"], ["note.md", "NOTE.md"]] {
        let mut files = entries(&manifest)?;
        for path in pair {
            files.push(BackupEntry::file(path, b"preserved".to_vec())?);
        }
        assert!(matches!(
            WorkspaceBackup::new(manifest.id(), files),
            Err(BackupError::Duplicate(_))
        ));
    }
    let source = WorkspaceBackup::new(manifest.id(), entries(&manifest)?)?.render()?;
    let mut value: serde_json::Value = serde_json::from_str(&source)?;
    let duplicate = value["entries"][1].clone();
    value["entries"]
        .as_array_mut()
        .ok_or("missing entries")?
        .push(duplicate);
    assert!(matches!(
        WorkspaceBackup::parse(&value.to_string()),
        Err(BackupError::Duplicate(_))
    ));
    Ok(())
}
#[test]
fn traversal_absolute_reserved_and_nonportable_paths_are_rejected_at_construction() -> TestResult {
    for path in [
        "",
        "/root",
        "../escape",
        "a/../b",
        "a//b",
        "./x",
        "a/",
        "a\\b",
        "C:/x",
        "a\n.md",
        "NUL",
        "con.txt",
        "COM1.md",
        "a/PRN",
        "a.",
        "a ",
        "a?b",
        "a*b",
        "a<b",
        "a|b",
        "a\"b",
    ] {
        assert!(
            matches!(BackupEntry::file(path, vec![]), Err(BackupError::Path(_))),
            "{path:?}"
        );
    }
    assert!(BackupEntry::directory(&"a/".repeat(MAX_BACKUP_DEPTH)).is_err());
    assert!(BackupEntry::directory(&"a".repeat(1025)).is_err());
    BackupEntry::file("汉字/记录.md", vec![])?;
    Ok(())
}
#[test]
fn parent_files_missing_directories_and_mismatched_manifest_are_not_successful_archives()
-> TestResult {
    let manifest = WorkspaceManifest::new();
    let mut files = entries(&manifest)?;
    files.push(BackupEntry::file("missing/note.md", vec![])?);
    assert!(matches!(
        WorkspaceBackup::new(manifest.id(), files),
        Err(BackupError::Parent(_))
    ));
    let mut files = entries(&manifest)?;
    files.extend([
        BackupEntry::file("parent", vec![])?,
        BackupEntry::file("parent/child.md", vec![])?,
    ]);
    assert!(matches!(
        WorkspaceBackup::new(manifest.id(), files),
        Err(BackupError::Parent(_))
    ));
    assert!(matches!(
        WorkspaceBackup::new(WorkspaceId::new(), entries(&manifest)?),
        Err(BackupError::Workspace)
    ));
    assert!(matches!(
        WorkspaceBackup::new(manifest.id(), vec![]),
        Err(BackupError::Workspace)
    ));
    let files = vec![
        BackupEntry::directory(".dian")?,
        BackupEntry::file(".dian/workspace.json", vec![0xff])?,
    ];
    assert!(WorkspaceBackup::new(manifest.id(), files).is_err());
    Ok(())
}
#[test]
fn source_and_entry_count_budgets_reject_complete_inputs_instead_of_truncating_them() -> TestResult
{
    let manifest = WorkspaceManifest::new();
    let mut files = entries(&manifest)?;
    files.push(BackupEntry::file(
        "too-large.bin",
        vec![0; MAX_BACKUP_SOURCE_BYTES + 1],
    )?);
    assert!(matches!(
        WorkspaceBackup::new(manifest.id(), files),
        Err(BackupError::Limit {
            kind: "source bytes",
            limit: MAX_BACKUP_SOURCE_BYTES
        })
    ));
    let files = (0..=MAX_BACKUP_ENTRIES)
        .map(|i| BackupEntry::directory(&format!("folder{i}")))
        .collect::<std::result::Result<Vec<_>, _>>()?;
    assert!(matches!(
        WorkspaceBackup::new(manifest.id(), files),
        Err(BackupError::Limit {
            kind: "entry count",
            limit: MAX_BACKUP_ENTRIES
        })
    ));
    Ok(())
}

#[test]
fn exact_path_depth_length_and_entry_count_limits_are_accepted() -> TestResult {
    let manifest = WorkspaceManifest::new();
    let depth = vec!["a"; MAX_BACKUP_DEPTH].join("/");
    BackupEntry::directory(&depth)?;
    assert!(BackupEntry::directory(&format!("{depth}/a")).is_err());
    let path = format!("{}/{}", vec!["a".repeat(200); 5].join("/"), "b".repeat(19));
    assert_eq!(path.len(), 1024);
    BackupEntry::file(&path, vec![])?;
    assert!(BackupEntry::file(&format!("{path}x"), vec![]).is_err());
    let mut all = entries(&manifest)?;
    for index in 0..MAX_BACKUP_ENTRIES - 2 {
        all.push(BackupEntry::directory(&format!("folder{index}"))?);
    }
    let backup = WorkspaceBackup::new(manifest.id(), all)?;
    assert_eq!(backup.entries().count(), MAX_BACKUP_ENTRIES);
    let mut overflow: Vec<_> = backup.entries().cloned().collect();
    overflow.push(BackupEntry::directory("over-the-limit")?);
    assert!(matches!(
        WorkspaceBackup::new(manifest.id(), overflow),
        Err(BackupError::Limit {
            kind: "entry count",
            ..
        })
    ));
    Ok(())
}

#[test]
fn oversized_encoded_file_is_rejected_by_budget_before_attempting_hex_decode() -> TestResult {
    let manifest = WorkspaceManifest::new();
    let backup = WorkspaceBackup::new(manifest.id(), entries(&manifest)?)?;
    let mut record: serde_json::Value = serde_json::from_str(&backup.render()?)?;
    // Deliberately invalid hex. The resource admission failure must win before decoding.
    record["entries"][1]["hex"] = "z".repeat((MAX_BACKUP_SOURCE_BYTES + 1) * 2).into();
    let source = record.to_string();
    assert!(matches!(
        WorkspaceBackup::parse(&source),
        Err(BackupError::Limit {
            kind: "source bytes",
            limit: MAX_BACKUP_SOURCE_BYTES
        })
    ));
    Ok(())
}

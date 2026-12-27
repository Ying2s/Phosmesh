use dian_core::{
    BackupEntry, BackupError, MAX_BACKUP_BYTES, WorkspaceBackup, WorkspaceManifest, fingerprint,
};
use std::io::{self, Read, Write};
type TestResult = Result<(), Box<dyn std::error::Error>>;

fn archive() -> Result<WorkspaceBackup, Box<dyn std::error::Error>> {
    let manifest = WorkspaceManifest::new();
    Ok(WorkspaceBackup::new(
        manifest.id(),
        [
            BackupEntry::directory(".dian")?,
            BackupEntry::file(".dian/workspace.json", manifest.render()?.into_bytes())?,
            BackupEntry::directory("空目录")?,
            BackupEntry::file("binary.bin", (0..=255).cycle().take(200_007).collect())?,
            BackupEntry::file("empty", Vec::new())?,
        ],
    )?)
}
struct ShortWriter {
    bytes: Vec<u8>,
    remaining: Option<usize>,
}
impl Write for ShortWriter {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        let n = bytes.len().min(7).min(self.remaining.unwrap_or(usize::MAX));
        if n == 0 && !bytes.is_empty() {
            return Err(io::Error::other("injected output failure"));
        }
        self.bytes.extend_from_slice(&bytes[..n]);
        if let Some(remaining) = &mut self.remaining {
            *remaining -= n;
        }
        Ok(n)
    }
    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}
struct ShortReader<R>(R);
impl<R: Read> Read for ShortReader<R> {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        let n = out.len().min(3);
        self.0.read(&mut out[..n])
    }
}
#[test]
fn stream_is_byte_compatible_with_v1_and_hashes_actual_partial_reads_and_writes() -> TestResult {
    let expected = archive()?;
    let mut output = ShortWriter {
        bytes: Vec::new(),
        remaining: None,
    };
    let receipt = expected.write_stream(&mut output)?;
    assert_eq!(output.bytes, expected.render()?.into_bytes());
    assert_eq!(receipt.sha256, fingerprint(&output.bytes));
    assert_eq!(receipt.bytes, output.bytes.len());
    let (restored, read) = WorkspaceBackup::read_stream(ShortReader(output.bytes.as_slice()))?;
    assert_eq!(restored, expected);
    assert_eq!(read, receipt);
    Ok(())
}
#[test]
fn stream_rejects_truncation_trailing_data_bad_versions_and_checksum_changes() -> TestResult {
    let source = archive()?.render()?;
    let mut version: serde_json::Value = serde_json::from_str(&source)?;
    version["schema"] = 99.into();
    for bad in [
        source[..source.len() - 1].to_owned(),
        format!("{source} garbage"),
        version.to_string(),
        source.replace("000102030405", "000102030406"),
    ] {
        assert!(WorkspaceBackup::read_stream(bad.as_bytes()).is_err());
    }
    let whitespace = format!("{source}\n\t ");
    let (_, receipt) = WorkspaceBackup::read_stream(whitespace.as_bytes())?;
    assert_eq!(receipt.sha256, fingerprint(whitespace.as_bytes()));
    Ok(())
}
#[test]
fn stream_io_failure_is_a_typed_failure_and_never_a_successful_prefix() -> TestResult {
    let mut output = ShortWriter {
        bytes: Vec::new(),
        remaining: Some(1234),
    };
    assert!(matches!(
        archive()?.write_stream(&mut output),
        Err(BackupError::Io(_))
    ));
    assert_eq!(output.bytes.len(), 1234);
    assert!(WorkspaceBackup::read_stream(output.bytes.as_slice()).is_err());
    struct FailedInput;
    impl Read for FailedInput {
        fn read(&mut self, _: &mut [u8]) -> io::Result<usize> {
            Err(io::Error::other("input permission revoked"))
        }
    }
    assert!(matches!(
        WorkspaceBackup::read_stream(FailedInput),
        Err(BackupError::Io(_))
    ));
    Ok(())
}

#[test]
fn stream_archive_budget_includes_trailing_whitespace_and_stops_at_the_next_byte() -> TestResult {
    let expected = archive()?;
    let source = expected.render()?;
    for extra in [0, 1] {
        let padding = MAX_BACKUP_BYTES - source.len() + extra;
        let input = source
            .as_bytes()
            .chain(io::repeat(b' ').take(padding as u64));
        let result = WorkspaceBackup::read_stream(input);
        if extra == 0 {
            let (observed, receipt) = result?;
            assert_eq!(observed, expected);
            assert_eq!(receipt.bytes, MAX_BACKUP_BYTES);
        } else {
            assert!(matches!(result, Err(BackupError::Io(e))
                if e.to_string().contains("backup archive byte limit exceeded")));
        }
    }
    Ok(())
}

#[test]
fn a_failed_output_flush_cannot_publish_a_stream_receipt() -> TestResult {
    struct FailedFlush;
    impl Write for FailedFlush {
        fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
            Ok(bytes.len())
        }
        fn flush(&mut self) -> io::Result<()> {
            Err(io::Error::other("archive flush failed"))
        }
    }
    assert!(
        matches!(archive()?.write_stream(FailedFlush), Err(BackupError::Io(e))
        if e.to_string() == "archive flush failed")
    );
    Ok(())
}

use super::*;
use serde::ser::{SerializeSeq, SerializeStruct};
use sha2::{Digest, Sha256};
use std::{
    fmt,
    io::{self, Read, Write},
};

fn stream_error(error: serde_json::Error) -> BackupError {
    if error.is_io() {
        BackupError::Io(error.into())
    } else {
        BackupError::Record(error.to_string())
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct BackupStreamReceipt {
    pub sha256: String,
    pub bytes: usize,
}
struct Meter<T> {
    io: T,
    bytes: usize,
    digest: Sha256,
}
impl<T> Meter<T> {
    fn new(io: T) -> Self {
        Self {
            io,
            bytes: 0,
            digest: Sha256::new(),
        }
    }
    fn receipt(self) -> BackupStreamReceipt {
        BackupStreamReceipt {
            bytes: self.bytes,
            sha256: encode(&self.digest.finalize()),
        }
    }
}
impl<R: Read> Read for Meter<R> {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        if out.is_empty() {
            return Ok(0);
        }
        let count = out
            .len()
            .min(MAX_BACKUP_BYTES.saturating_sub(self.bytes) + 1);
        let n = self.io.read(&mut out[..count])?;
        self.bytes += n;
        self.digest.update(&out[..n]);
        if self.bytes > MAX_BACKUP_BYTES {
            return Err(io::Error::other("backup archive byte limit exceeded"));
        }
        Ok(n)
    }
}
impl<W: Write> Write for Meter<W> {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        if bytes.len() > MAX_BACKUP_BYTES.saturating_sub(self.bytes) {
            return Err(io::Error::other("backup archive byte limit exceeded"));
        }
        let n = self.io.write(bytes)?;
        self.bytes += n;
        self.digest.update(&bytes[..n]);
        Ok(n)
    }
    fn flush(&mut self) -> io::Result<()> {
        self.io.flush()
    }
}
struct Archive<'a>(&'a WorkspaceBackup);
struct Entries<'a>(&'a WorkspaceBackup);
struct Entry<'a>(&'a BackupEntry);
struct Hex<'a>(&'a [u8]);
impl fmt::Display for Hex<'_> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        for chunk in self.0.chunks(4096) {
            f.write_str(&encode(chunk))?;
        }
        Ok(())
    }
}
impl Serialize for Hex<'_> {
    fn serialize<S: serde::Serializer>(
        &self,
        serializer: S,
    ) -> std::result::Result<S::Ok, S::Error> {
        serializer.collect_str(self)
    }
}
impl Serialize for Archive<'_> {
    fn serialize<S: serde::Serializer>(
        &self,
        serializer: S,
    ) -> std::result::Result<S::Ok, S::Error> {
        let mut record = serializer.serialize_struct("Wire", 3)?;
        record.serialize_field("schema", &1u32)?;
        record.serialize_field("workspace", &self.0.workspace)?;
        record.serialize_field("entries", &Entries(self.0))?;
        record.end()
    }
}
impl Serialize for Entries<'_> {
    fn serialize<S: serde::Serializer>(
        &self,
        serializer: S,
    ) -> std::result::Result<S::Ok, S::Error> {
        let mut entries = serializer.serialize_seq(Some(self.0.entries.len()))?;
        for entry in self.0.entries.values() {
            entries.serialize_element(&Entry(entry))?;
        }
        entries.end()
    }
}
impl Serialize for Entry<'_> {
    fn serialize<S: serde::Serializer>(
        &self,
        serializer: S,
    ) -> std::result::Result<S::Ok, S::Error> {
        let mut entry = serializer
            .serialize_struct("EntryWire", if self.0.contents.is_some() { 4 } else { 2 })?;
        entry.serialize_field(
            "kind",
            if self.0.contents.is_some() {
                "file"
            } else {
                "directory"
            },
        )?;
        entry.serialize_field("path", &self.0.path)?;
        if let Some(bytes) = &self.0.contents {
            entry.serialize_field("hex", &Hex(bytes))?;
            entry.serialize_field("sha256", &fingerprint(bytes))?;
        }
        entry.end()
    }
}
impl WorkspaceBackup {
    /// Compatible v1 output without constructing a full hex archive String.
    pub fn write_stream(&self, output: impl Write) -> Result<BackupStreamReceipt> {
        let mut meter = Meter::new(output);
        serde_json::to_writer(&mut meter, &Archive(self)).map_err(stream_error)?;
        meter.flush().map_err(BackupError::Io)?;
        Ok(meter.receipt())
    }
    /// Bounded reader; validates the complete archive and trailing bytes before admission.
    /// Decoded entries remain bounded by the existing 64MiB source budget.
    pub fn read_stream(input: impl Read) -> Result<(Self, BackupStreamReceipt)> {
        let mut input = io::BufReader::with_capacity(65536, Meter::new(input));
        let wire: Wire = serde_json::from_reader(&mut input).map_err(stream_error)?;
        let backup = Self::from_wire(wire)?;
        Ok((backup, input.into_inner().receipt()))
    }
}

#[cfg(test)]
#[path = "stream_tests.rs"]
mod backup_tests;

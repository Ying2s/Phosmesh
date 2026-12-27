use super::*;

#[derive(Default)]
struct ObservedSink {
    written: usize,
    flushes: usize,
}
impl Write for ObservedSink {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        self.written += bytes.len();
        Ok(bytes.len())
    }
    fn flush(&mut self) -> io::Result<()> {
        self.flushes += 1;
        Ok(())
    }
}

#[test]
fn archive_output_budget_accepts_the_real_limit_and_stops_before_the_next_write() -> io::Result<()>
{
    let mut sink = ObservedSink::default();
    let mut output = Meter::new(&mut sink);
    let bytes = io::copy(
        &mut io::repeat(0).take(MAX_BACKUP_BYTES as u64),
        &mut output,
    )?;
    assert_eq!(bytes, MAX_BACKUP_BYTES as u64);
    assert!(output.write(&[42]).is_err());
    output.flush()?;
    let receipt = output.receipt();
    assert_eq!(receipt.bytes, MAX_BACKUP_BYTES);
    assert_eq!(sink.written, MAX_BACKUP_BYTES);
    assert_eq!(sink.flushes, 1);
    Ok(())
}

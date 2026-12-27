//! Real enumeration uses these admission guards for every entry/document. Test the public
//! resource contract without creating a hundred thousand temporary filesystem entries.
use super::{Error, scan::EnumerationBudget};

#[test]
fn enumeration_admits_exactly_one_hundred_thousand_entries_then_fails() -> Result<(), Error> {
    let mut budget = EnumerationBudget::default();
    for _ in 0..100_000 {
        budget.entry()?;
    }
    assert!(matches!(
        budget.entry(),
        Err(Error::ScanLimit {
            kind: "directory entries",
            limit: 100_000
        })
    ));
    Ok(())
}

#[test]
fn enumeration_admits_exactly_twenty_thousand_documents_then_fails() -> Result<(), Error> {
    let mut budget = EnumerationBudget::default();
    for _ in 0..20_000 {
        budget.document()?;
    }
    assert!(matches!(
        budget.document(),
        Err(Error::ScanLimit {
            kind: "document count",
            limit: 20_000
        })
    ));
    Ok(())
}

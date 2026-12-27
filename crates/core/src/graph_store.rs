use crate::{Error, Graph, GraphState, OperationId, Result, WriteDecision};
use serde::{
    Deserialize, Serialize,
    de::{MapAccess, Visitor},
};
use std::{
    collections::{BTreeMap, btree_map::Entry},
    fmt,
    marker::PhantomData,
};

pub const MAX_GRAPH_BYTES: usize = 4 * 1024 * 1024;
pub const MAX_GRAPH_JOURNAL_BYTES: usize = 12 * MAX_GRAPH_BYTES + 1024;

pub(crate) fn unique_map<'de, D, K, V>(
    deserializer: D,
) -> std::result::Result<BTreeMap<K, V>, D::Error>
where
    D: serde::Deserializer<'de>,
    K: Deserialize<'de> + Ord + fmt::Display,
    V: Deserialize<'de>,
{
    struct Unique<K, V>(PhantomData<(K, V)>);
    impl<'de, K, V> Visitor<'de> for Unique<K, V>
    where
        K: Deserialize<'de> + Ord + fmt::Display,
        V: Deserialize<'de>,
    {
        type Value = BTreeMap<K, V>;
        fn expecting(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
            formatter.write_str("a map with unique identities")
        }
        fn visit_map<A: MapAccess<'de>>(
            self,
            mut access: A,
        ) -> std::result::Result<Self::Value, A::Error> {
            let mut values = BTreeMap::new();
            while let Some((key, value)) = access.next_entry::<K, V>()? {
                match values.entry(key) {
                    Entry::Vacant(entry) => {
                        entry.insert(value);
                    }
                    Entry::Occupied(entry) => {
                        return Err(serde::de::Error::custom(format!(
                            "duplicate identity: {}",
                            entry.key()
                        )));
                    }
                }
            }
            Ok(values)
        }
    }
    deserializer.deserialize_map(Unique(PhantomData))
}

/// Missing legacy fields are admitted; explicit nulls and duplicate keys are rejected.
pub(crate) fn present_unique_map<'de, D, K, V>(
    deserializer: D,
) -> std::result::Result<Option<BTreeMap<K, V>>, D::Error>
where
    D: serde::Deserializer<'de>,
    K: Deserialize<'de> + Ord + fmt::Display,
    V: Deserialize<'de>,
{
    unique_map(deserializer).map(Some)
}

/// Missing optional fields are admitted; explicit nulls are rejected.
pub(crate) fn present_field<'de, D, T>(deserializer: D) -> std::result::Result<Option<T>, D::Error>
where
    D: serde::Deserializer<'de>,
    T: Deserialize<'de>,
{
    T::deserialize(deserializer).map(Some)
}

impl GraphState {
    pub fn parse(source: &str) -> Result<Self> {
        if source.len() > MAX_GRAPH_BYTES {
            return Err(Error::Limit(MAX_GRAPH_BYTES));
        }
        let graph: Graph = serde_json::from_str(source).map_err(|e| Error::Graph(e.to_string()))?;
        Self::new(graph)
    }
    pub fn render(&self) -> Result<String> {
        let source =
            serde_json::to_string(self.graph()).map_err(|e| Error::Graph(e.to_string()))?;
        if source.len() > MAX_GRAPH_BYTES {
            return Err(Error::Limit(MAX_GRAPH_BYTES));
        }
        Ok(source)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct GraphWritePlan {
    operation: OperationId,
    baseline: Option<String>,
    proposed: String,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Journal {
    schema: u32,
    operation: OperationId,
    #[serde(deserialize_with = "required_baseline")]
    baseline: Option<String>,
    proposed: String,
}
fn required_baseline<'de, D: serde::Deserializer<'de>>(
    d: D,
) -> std::result::Result<Option<String>, D::Error> {
    Option::<String>::deserialize(d)
}
impl GraphWritePlan {
    pub fn new(operation: OperationId, baseline: Option<String>, proposed: String) -> Result<Self> {
        GraphState::parse(&proposed)?;
        if let Some(before) = &baseline {
            GraphState::parse(before)?;
        }
        Ok(Self {
            operation,
            baseline,
            proposed,
        })
    }
    pub fn operation(&self) -> OperationId {
        self.operation
    }
    pub fn baseline(&self) -> Option<&str> {
        self.baseline.as_deref()
    }
    pub fn proposed(&self) -> &str {
        &self.proposed
    }
    /// Explicit choice against the exact reviewed conflict, never a refreshed guard.
    pub fn resolve(
        &self,
        operation: OperationId,
        observed: Option<String>,
        resolved: String,
    ) -> Result<Self> {
        if operation == self.operation {
            return Err(Error::OperationReuse(operation));
        }
        if !matches!(
            self.reconcile(observed.as_deref()),
            WriteDecision::Conflict { .. }
        ) {
            return Err(Error::NotConflict(self.operation));
        }
        Self::new(operation, observed, resolved)
    }
    pub fn render_journal(&self) -> Result<String> {
        serde_json::to_string(&Journal {
            schema: 1,
            operation: self.operation,
            baseline: self.baseline.clone(),
            proposed: self.proposed.clone(),
        })
        .map_err(|e| Error::Journal(e.to_string()))
    }
    pub fn parse_journal(source: &str) -> Result<Self> {
        if source.len() > MAX_GRAPH_JOURNAL_BYTES {
            return Err(Error::Limit(MAX_GRAPH_JOURNAL_BYTES));
        }
        let journal: Journal =
            serde_json::from_str(source).map_err(|e| Error::Journal(e.to_string()))?;
        if journal.schema != 1 {
            return Err(Error::Schema(journal.schema));
        }
        Self::new(journal.operation, journal.baseline, journal.proposed)
    }
    pub fn reconcile(&self, observed: Option<&str>) -> WriteDecision {
        if observed == Some(self.proposed()) {
            WriteDecision::AlreadyApplied
        } else if observed == self.baseline() {
            WriteDecision::Apply
        } else {
            WriteDecision::Conflict {
                baseline: self.baseline.clone(),
                proposed: self.proposed.clone(),
                observed: observed.map(str::to_owned),
            }
        }
    }
    pub fn verify(&self, observed: Option<&str>) -> Result<()> {
        if observed != Some(self.proposed()) {
            return Err(Error::WriteVerification(self.operation));
        }
        Ok(())
    }
}

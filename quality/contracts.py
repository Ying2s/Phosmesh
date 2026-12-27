"""Project ownership rules. These inspect Cargo's resolved dependency graph."""

OWNERS = {
    "dian-core": "crates/core",
    "dian-application": "crates/application",
    "dian-host-fs": "crates/host-fs",
    "dian-native": "crates/native",
}
INWARD = {
    "dian-core": {"dian-core"},
    "dian-application": {"dian-core", "dian-application"},
    "dian-host-fs": {"dian-core", "dian-application", "dian-host-fs"},
    "dian-native": {"dian-core", "dian-application", "dian-native"},
}


def check_versions(baseline, channel, rust_version):
    if baseline == channel == rust_version:
        return []
    return [f"Rust version drift: baseline={baseline}, pin={channel}, manifest={rust_version}"]


def check_metadata(metadata):
    packages = {package["id"]: package for package in metadata["packages"]}
    nodes = {node["id"]: node for node in metadata["resolve"]["nodes"]}
    errors = []
    for member in metadata["workspace_members"]:
        name = packages[member]["name"]
        if name not in OWNERS:
            errors.append(f"Unassigned workspace owner: {name}")
    for member in metadata["workspace_members"]:
        owner = packages[member]["name"]
        if owner not in INWARD:
            continue
        pending = list(nodes[member]["dependencies"])
        seen = set()
        while pending:
            dependency = pending.pop()
            if dependency in seen:
                continue
            seen.add(dependency)
            name = packages[dependency]["name"]
            if (owner != "dian-native" and name.startswith(("jni", "ndk", "android"))) or (
                name.startswith("dian-") and name not in INWARD[owner]
            ):
                errors.append(f"Portable owner {owner} depends on forbidden owner/platform: {name}")
            pending.extend(nodes[dependency]["dependencies"])
    return errors

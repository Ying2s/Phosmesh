"""Behavior tests for ownership checks, using synthetic Cargo metadata."""

import unittest

from contracts import check_metadata, check_versions


def metadata(dependencies=(), extra=()):
    return {
        "workspace_members": ["core"],
        "packages": [
            {"id": "core", "name": "dian-core", "dependencies": []},
            *({"id": name, "name": name, "dependencies": []} for name in dependencies),
            *extra,
        ],
        "resolve": {
            "nodes": [
                {"id": "core", "dependencies": list(dependencies)},
                *({"id": name, "dependencies": []} for name in dependencies),
            ]
        },
    }


class OwnershipContract(unittest.TestCase):
    def test_portable_core_accepts_domain_dependencies(self):
        self.assertEqual(check_metadata(metadata(["serde", "uuid"])), [])

    def test_transitive_android_dependency_is_rejected(self):
        data = metadata(["adapter", "jni"])
        data["resolve"]["nodes"][0]["dependencies"] = ["adapter"]
        data["resolve"]["nodes"][1]["dependencies"] = ["jni"]
        self.assertTrue(any("jni" in error for error in check_metadata(data)))

    def test_unknown_workspace_owner_is_rejected(self):
        data = metadata(extra=[{"id": "ui", "name": "dian-ui"}])
        data["workspace_members"].append("ui")
        self.assertTrue(any("dian-ui" in error for error in check_metadata(data)))

    def test_outer_owner_cannot_become_a_core_dependency(self):
        data = metadata(["dian-application"])
        self.assertTrue(any("dian-application" in error for error in check_metadata(data)))

    def test_toolchain_drift_is_rejected(self):
        self.assertEqual(check_versions("1.99.1", "1.99.1", "1.99.1"), [])
        self.assertTrue(check_versions("1.99.1", "1.99.1", "1.99.0"))

    def test_assigned_application_and_host_owners_are_accepted(self):
        data = metadata(["dian-application", "dian-host-fs"])
        data["resolve"]["nodes"][0]["dependencies"] = []
        data["resolve"]["nodes"][1]["dependencies"] = ["core"]
        data["resolve"]["nodes"][2]["dependencies"] = ["dian-application", "core"]
        data["workspace_members"] += ["dian-application", "dian-host-fs"]
        self.assertEqual(check_metadata(data), [])

    def test_application_cannot_depend_on_host_executor(self):
        data = metadata(["dian-application", "dian-host-fs"])
        data["resolve"]["nodes"][0]["dependencies"] = []
        data["resolve"]["nodes"][1]["dependencies"] = ["dian-host-fs"]
        data["workspace_members"].append("dian-application")
        self.assertTrue(any("dian-host-fs" in error for error in check_metadata(data)))

    def test_native_owns_ffi_but_cannot_use_the_host_executor(self):
        data=metadata(["dian-native","jni","dian-application","dian-host-fs"])
        data["resolve"]["nodes"][0]["dependencies"]=[]
        data["resolve"]["nodes"][1]["dependencies"]=["jni","dian-application"]
        data["workspace_members"].append("dian-native")
        self.assertEqual(check_metadata(data),[])
        data["resolve"]["nodes"][1]["dependencies"].append("dian-host-fs")
        self.assertTrue(any("dian-host-fs" in error for error in check_metadata(data)))
        data["resolve"]["nodes"][0]["dependencies"]=["dian-native"]
        self.assertTrue(any("dian-native" in error for error in check_metadata(data)))


if __name__ == "__main__":
    unittest.main()

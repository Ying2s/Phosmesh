"""Offline app permissions must survive manifest merging."""
import unittest

from android import checked_app_permissions


class AppPermissionsTest(unittest.TestCase):
    base = "package: com.dian.app\nuses-permission: name='android.permission.RECORD_AUDIO'\n"

    def test_accepts_optional_offline_capabilities(self):
        output = self.base + "uses-permission: name='android.permission.ACCESS_NETWORK_STATE'\n"
        self.assertEqual(checked_app_permissions(output),
                         ['android.permission.ACCESS_NETWORK_STATE', 'android.permission.RECORD_AUDIO'])

    def test_rejects_unreviewed_permissions_and_incomplete_output(self):
        for value in ('', 'package: com.dian.app', self.base.replace('dian.app', 'other'),
                      self.base + "uses-permission: name='android.permission.INTERNET'",
                      self.base + "uses-permission-sdk-23: name='android.permission.MANAGE_EXTERNAL_STORAGE'",
                      self.base + 'uses-permission: malformed'):
            with self.subTest(value=value), self.assertRaises(ValueError):
                checked_app_permissions(value)

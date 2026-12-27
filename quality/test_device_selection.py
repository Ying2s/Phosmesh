"""Focused device checks cannot silently become empty or masquerade as full discovery."""
import unittest
from unittest.mock import call, patch
from device_run import DEVICE_PHASES, FIXTURE_MODES, selected_phases, select_serial, study_device_acceptance


class DeviceSelectionTests(unittest.TestCase):
    def test_explicit_serial_never_falls_back_to_another_device(self):
        self.assertEqual(select_serial(['owned', 'other'], 'owned'), 'owned')
        self.assertEqual(select_serial(['only'], None), 'only')
        for devices, requested in [(['other'], 'owned'), (['owned', 'other'], None), ([], None)]:
            with self.assertRaises(ValueError):
                select_serial(devices, requested)

    def test_default_selection_includes_all_functional_and_capacity_phases(self):
        self.assertEqual(selected_phases(None), DEVICE_PHASES)
        self.assertTrue({'tags', 'links', 'media', 'observation', 'permission', 'draft', 'creation', 'backup', 'scale'}.issubset(DEVICE_PHASES))
        self.assertEqual(FIXTURE_MODES['media'], 'media')
        self.assertEqual(set(FIXTURE_MODES), set(DEVICE_PHASES))

    def test_focused_selection_preserves_requested_order_and_excludes_unrequested_scale(self):
        self.assertEqual(selected_phases(['timeline', 'observation']), ('timeline', 'observation'))
        self.assertEqual({FIXTURE_MODES[p] for p in selected_phases(['timeline', 'observation'])}, {'small'})

    def test_quick_tools_and_gestures_use_checked_modern_fixtures(self):
        selected = selected_phases(['canvas-gestures', 'canvas-tools'])
        self.assertEqual(selected, ('canvas-gestures', 'canvas-tools'))
        self.assertEqual({FIXTURE_MODES[p] for p in selected}, {'quick'})

    def test_drag_release_is_in_full_acceptance_and_uses_quick_geometry(self):
        self.assertEqual(selected_phases(None).count('drag-release'), 1)
        self.assertEqual(selected_phases(['drag-release']), ('drag-release',))
        self.assertEqual(FIXTURE_MODES['drag-release'], 'quick')

    def test_empty_unknown_and_duplicate_selections_are_failures(self):
        for invalid in ([], ['unknown'], ['timeline', 'timeline']):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                selected_phases(invalid)
        with patch('device_run.DEVICE_PHASES', ()), self.assertRaises(ValueError):
            selected_phases(None)

    def test_wide_study_restores_existing_density_when_instrumentation_fails(self):
        with (
            patch('device_run.adb', side_effect=['redroid\n', 'Physical density: 420\nOverride density: 320\n', '', '']) as adb,
            patch('device_run.device_acceptance', side_effect=ValueError('failed')) as accept,
        ):
            with self.assertRaisesRegex(ValueError, 'failed'):
                study_device_acceptance(wide=True)
        accept.assert_called_once_with(('study',), report_name='study-device-wide')
        self.assertEqual(adb.call_args_list[-2:], [
            call('shell', 'wm', 'density', '240'),
            call('shell', 'wm', 'density', '320'),
        ])


if __name__ == '__main__':
    unittest.main()

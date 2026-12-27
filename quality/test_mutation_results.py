"""A runner error is not evidence that a mutation failed to compile."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location('dian_quality', Path(__file__).resolve().parents[1] / 'scripts/quality.py')
QUALITY = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(QUALITY)


def outcome(scenario, summary, status='Success'):
    return {'scenario': scenario, 'summary': summary, 'log_path': 'log/scenario.log',
            'phase_results': [{'process_status': status}]}


class MutationResultTests(unittest.TestCase):
    def verify(self, outcomes):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / 'mutants.out'
            directory.mkdir()
            (directory / 'outcomes.json').write_text(json.dumps({'outcomes': outcomes}))
            QUALITY.verify_mutation_results(['cargo', 'mutants', '--output', temporary])

    def test_compiler_rejection_and_caught_mutant_are_valid(self):
        self.verify([outcome('Baseline', 'Success'),
                     outcome({'Mutant': {}}, 'Unviable', {'Failure': 101}),
                     outcome({'Mutant': {}}, 'CaughtMutant', {'Failure': 100})])

    def test_cli_failure_is_rejected_even_with_a_caught_mutant(self):
        with self.assertRaisesRegex(ValueError, 'infrastructure failed'):
            self.verify([outcome('Baseline', 'Success'),
                         outcome({'Mutant': {}}, 'CaughtMutant', {'Failure': 100}),
                         outcome({'Mutant': {}}, 'Unviable', {'Failure': 2})])

    def test_missing_or_failed_baseline_is_rejected(self):
        for baseline in ([], [outcome('Baseline', 'Failure', {'Failure': 4})]):
            with self.subTest(baseline=baseline), self.assertRaisesRegex(ValueError, 'baseline'):
                self.verify(baseline + [outcome({'Mutant': {}}, 'CaughtMutant', {'Failure': 100})])

    def test_empty_and_all_unviable_runs_are_rejected(self):
        for mutants in ([], [outcome({'Mutant': {}}, 'Unviable', {'Failure': 4})]):
            with self.subTest(mutants=mutants), self.assertRaisesRegex(ValueError, 'no viable mutants'):
                self.verify([outcome('Baseline', 'Success')] + mutants)

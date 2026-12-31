import unittest

from instrumentation_report import YANDEX_NERO, EXPECTED, SWITCH_TEST, EBOOK_TESTS, SAVED_ACCESS_TESTS, parse


def sample(items=None, fail=None, skip=None, omit=None, finish=True):
    items = sorted(EXPECTED if items is None else items)
    lines = []
    for cls, name in items:
        if name == omit:
            continue
        def event(code):
            lines.extend([
                f"INSTRUMENTATION_STATUS: class={cls}",
                f"INSTRUMENTATION_STATUS: test={name}",
                f"INSTRUMENTATION_STATUS: numtests={len(items)}",
                f"INSTRUMENTATION_STATUS_CODE: {code}",
            ])
        event(1)
        event(-2 if name == fail else -3 if name == skip else 0)
    if finish:
        lines.extend([f"OK ({len(items)} tests)", "INSTRUMENTATION_CODE: -1"])
    return "\r\n".join(lines)


class InstrumentationReportTest(unittest.TestCase):
    def test_passes_only_complete_run(self):
        result = parse(sample())
        self.assertTrue(result["ok"], result)
        self.assertEqual(len(result["passed"]), len(EXPECTED))

    def test_failure_even_with_success_exit_and_summary(self):
        self.assertFalse(parse(sample(fail=next(iter(EXPECTED))[1]))["ok"])

    def test_skip_is_not_pass(self):
        self.assertFalse(parse(sample(skip=next(iter(EXPECTED))[1]))["ok"])

    def test_missing_and_truncated_run(self):
        self.assertFalse(parse(sample(omit=next(iter(EXPECTED))[1]))["ok"])
        self.assertFalse(parse(sample(finish=False))["ok"])

    def test_wrong_result_code_and_count(self):
        self.assertFalse(parse(sample().replace("INSTRUMENTATION_CODE: -1",
                                                "INSTRUMENTATION_CODE: 0"))["ok"])
        self.assertFalse(parse(sample().replace(f"numtests={len(EXPECTED)}", f"numtests={len(EXPECTED)+1}"))["ok"])

    def test_targeted_provider_switch_requires_exact_test(self):
        self.assertTrue(parse(sample(SWITCH_TEST), SWITCH_TEST, exact=True)["ok"])
        self.assertFalse(parse(sample(), SWITCH_TEST, exact=True)["ok"])
        self.assertFalse(parse(sample(SWITCH_TEST, fail="providerSwitch"), SWITCH_TEST, exact=True)["ok"])
        self.assertFalse(parse(sample(SWITCH_TEST), EXPECTED)["ok"])

    def test_targeted_ebook_run_requires_saved_archive_actions(self):
        self.assertIn(("ru.nyxor.bookfetch.SavedBookAccessTest", "originalZipUsesReadOnlyContentIntent"), EBOOK_TESTS)
        self.assertTrue(parse(sample(EBOOK_TESTS), EBOOK_TESTS, exact=True)["ok"])
        self.assertFalse(parse(sample(EBOOK_TESTS - SAVED_ACCESS_TESTS), EBOOK_TESTS, exact=True)["ok"])

    def test_yandex_queue_requires_every_profile_and_failure_case(self):
        self.assertTrue(parse(sample(YANDEX_NERO), YANDEX_NERO, exact=True)["ok"])
        self.assertFalse(parse(sample(YANDEX_NERO, omit="vbrRetry"), YANDEX_NERO, exact=True)["ok"])
        self.assertFalse(parse(sample(YANDEX_NERO, skip="invalidInputsNeverPublish"), YANDEX_NERO, exact=True)["ok"])

    def test_abort(self):
        self.assertFalse(parse(sample() + "\nINSTRUMENTATION_ABORTED: crash")["ok"])

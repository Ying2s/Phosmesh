"""R8 may rename/remove native-only references even when ELF exports are intact."""
import unittest

from jni_dex import verify_xml

GLUE = '''
boltffi_jni_lookup_global_class_with_diagnostic(env, "com/dian/generated/Native", "native", &cls);
boltffi_jni_lookup_global_class_with_diagnostic(env, "com/dian/generated/PlatformStorageCallbacks", "callback", &cls);
boltffi_jni_lookup_static_method_with_diagnostic(env, cls, "com/dian/generated/PlatformStorageCallbacks", "perform", "perform", "(JJ[B)[B", "sig", &method);
FindClass(env, "com/dian/generated/BoltFfiErrorBufferException");
GetMethodID(env, cls, "<init>", "([B)V");
JNICALL Java_com_dian_generated_Native_boltffi_1success_1bytes(env);
'''
KOTLIN = '@JvmStatic external fun boltffi_success_bytes()'
XML = '''<api><package name="com.dian.generated">
<class name="Native"><method name="boltffi_success_bytes" native="true" static="true" return="void"/></class>
<class name="PlatformStorageCallbacks"><method name="perform" static="true" return="byte[]">
<parameter type="long"/><parameter type="long"/><parameter type="byte[]"/></method></class>
<class name="BoltFfiErrorBufferException"><constructor name="BoltFfiErrorBufferException" static="false"><parameter type="byte[]"/></constructor></class>
</package></api>'''


class JniDexTests(unittest.TestCase):
    def test_exact_native_callback_and_error_constructor_survive_r8(self):
        actual = verify_xml([XML], GLUE, KOTLIN)
        self.assertEqual(len(actual['classes']), 3)
        self.assertEqual(actual['native_methods'], ['boltffi_success_bytes'])
        self.assertIn(('com.dian.generated.PlatformStorageCallbacks', 'perform', '(JJ[B)[B', True), actual['upcall_signatures'])

    def test_renamed_or_missing_native_only_class_is_rejected(self):
        for broken in [XML.replace('name="PlatformStorageCallbacks"', 'name="a"'),
                       XML.replace('name="BoltFfiErrorBufferException"', 'name="b"')]:
            with self.subTest(broken=broken), self.assertRaisesRegex(ValueError, 'JNI classes'):
                verify_xml([broken], GLUE, KOTLIN)

    def test_callback_name_static_kind_arguments_and_return_are_exact(self):
        for original, replacement in [('name="perform"', 'name="a"'),
                                      ('name="perform" static="true"', 'name="perform" static="false"'),
                                      ('return="byte[]"', 'return="java.lang.String"'),
                                      ('type="long"', 'type="int"')]:
            with self.subTest(replacement=replacement), self.assertRaisesRegex(ValueError, 'upcall signatures'):
                verify_xml([XML.replace(original, replacement)], GLUE, KOTLIN)

    def test_error_constructor_requires_byte_array_and_an_instance(self):
        for broken in [XML.replace('static="false"', 'static="true"'),
                       XML.replace('<parameter type="byte[]"/></constructor>', '<parameter type="java.lang.String"/></constructor>')]:
            with self.subTest(broken=broken), self.assertRaisesRegex(ValueError, 'upcall signatures'):
                verify_xml([broken], GLUE, KOTLIN)

    def test_native_method_renaming_removal_or_conversion_is_rejected(self):
        for broken in [XML.replace('name="boltffi_success_bytes"', 'name="a"'),
                       XML.replace('native="true"', 'native="false"')]:
            with self.subTest(broken=broken), self.assertRaisesRegex(ValueError, 'native methods'):
                verify_xml([broken], GLUE, KOTLIN)

    def test_empty_unknown_or_duplicate_inspection_models_are_failures(self):
        for documents in [[], ['<unknown/>'], [XML, XML]]:
            with self.subTest(documents=documents), self.assertRaises(ValueError):
                verify_xml(documents, GLUE, KOTLIN)
        with self.assertRaisesRegex(ValueError, 'empty or.*unsupported'):
            verify_xml([XML], '', KOTLIN)

    def test_c_helpers_without_managed_declarations_need_no_dex_method(self):
        extra = GLUE + 'JNICALL Java_com_dian_generated_Native_unused_1helper(env);'
        result = verify_xml([XML], extra, KOTLIN)
        self.assertEqual(result['c_exports_without_managed_declarations'], ['unused_helper'])
        self.assertEqual(result['native_methods'], ['boltffi_success_bytes'])

    def test_managed_native_declaration_without_c_export_is_rejected(self):
        with self.assertRaisesRegex(ValueError, 'lack C exports'):
            verify_xml([XML], GLUE, KOTLIN + '\n@JvmStatic external fun missing()')

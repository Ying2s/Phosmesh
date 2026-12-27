"""Check the shipped R8 DEX against the generated native upcall/downcall ABI."""
import hashlib
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile


def descriptor(name):
    dimensions = 0
    while name.endswith('[]'):
        dimensions += 1
        name = name[:-2]
    primitives = {'void': 'V', 'boolean': 'Z', 'byte': 'B', 'char': 'C', 'short': 'S',
                  'int': 'I', 'long': 'J', 'float': 'F', 'double': 'D'}
    return '[' * dimensions + primitives.get(name, 'L' + name.replace('.', '/') + ';')


def contract(glue, kotlin):
    classes = set(re.findall(r'FindClass\(env,\s*"(com/dian/generated/[^\"]+)"', glue))
    classes.update(re.findall(r'boltffi_jni_lookup_global_class_with_diagnostic\(env,\s*"([^\"]+)"', glue))
    callbacks = re.findall(
        r'boltffi_jni_lookup_static_method_with_diagnostic\(env,\s*\w+,\s*"([^\"]+)",\s*"[^\"]+",\s*"([^\"]+)",\s*"([^\"]+)"', glue)
    natives = set(re.findall(r'JNICALL\s+Java_com_dian_generated_Native_(\w+)\(', glue))
    exported = {name.replace('_1', '_') for name in natives}
    declared = set(re.findall(r'@JvmStatic\s+external fun\s+(\w+)\(', kotlin))
    if not classes or not callbacks or not natives or not declared or '"<init>", "([B)V"' not in glue:
        raise ValueError('Generated JNI contract is empty or has an unsupported constructor shape')
    if not declared.issubset(exported):
        raise ValueError('Managed JNI declarations lack C exports: ' + repr(sorted(declared - exported)))
    required = {(cls.replace('/', '.'), name, signature, True) for cls, name, signature in callbacks}
    required.add(('com.dian.generated.BoltFfiErrorBufferException', '<init>', '([B)V', False))
    return {name.replace('/', '.') for name in classes}, required, declared, exported - declared


def verify_xml(documents, glue, kotlin):
    classes = set()
    methods = set()
    natives = set()
    for document in documents:
        root = ET.fromstring(document)
        if root.tag != 'api':
            raise ValueError('DEX inspection did not return an API model')
        for package in root.findall('package'):
            for cls in package.findall('class'):
                name = '.'.join(filter(None, (package.get('name'), cls.get('name'))))
                if name in classes:
                    raise ValueError('Duplicate DEX class: ' + name)
                classes.add(name)
                for method in list(cls):
                    if method.tag not in ('constructor', 'method'):
                        continue
                    constructor = method.tag == 'constructor'
                    signature = '(' + ''.join(descriptor(p.attrib['type']) for p in method.findall('parameter')) + ')'
                    signature += 'V' if constructor else descriptor(method.attrib['return'])
                    key = (name, '<init>' if constructor else method.attrib['name'], signature, method.get('static') == 'true')
                    methods.add(key)
                    if name == 'com.dian.generated.Native' and method.get('native') == 'true' and method.get('static') == 'true':
                        natives.add(method.attrib['name'])
    needed_classes, needed_methods, needed_natives, extra_exports = contract(glue, kotlin)
    if not needed_classes.issubset(classes):
        raise ValueError('R8 removed or renamed JNI classes: ' + repr(sorted(needed_classes - classes)))
    if not needed_methods.issubset(methods):
        raise ValueError('R8 removed or changed JNI upcall signatures: ' + repr(sorted(needed_methods - methods)))
    if not needed_natives.issubset(natives):
        raise ValueError('R8 removed or renamed JNI native methods: ' + repr(sorted(needed_natives - natives)))
    return {'classes': sorted(needed_classes), 'upcall_signatures': sorted(needed_methods),
            'native_methods': sorted(needed_natives), 'c_exports_without_managed_declarations': sorted(extra_exports)}


def verify_apk(apk, glue, kotlin, dexdump, reports):
    documents = []
    hashes = {}
    with tempfile.TemporaryDirectory(prefix='phosmesh-dex-') as temporary, zipfile.ZipFile(apk) as archive:
        dexes = sorted(name for name in archive.namelist() if re.fullmatch(r'classes(?:[2-9]|[1-9][0-9]+)?\.dex', name))
        if not dexes:
            raise ValueError('Release APK contains no DEX')
        for name in dexes:
            source = Path(temporary) / name
            source.write_bytes(archive.read(name))
            document = subprocess.check_output([str(dexdump), '-l', 'xml', str(source)])
            output = Path(reports) / ('release-' + name + '.xml')
            output.write_bytes(document)
            hashes[output.name] = hashlib.sha256(document).hexdigest()
            documents.append(document)
    return {**verify_xml(documents, Path(glue).read_text(), Path(kotlin).read_text()), 'dex_reports_sha256': hashes,
            'generated_glue_sha256': hashlib.sha256(Path(glue).read_bytes()).hexdigest()}

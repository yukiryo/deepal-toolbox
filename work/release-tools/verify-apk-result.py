import hashlib
import importlib.util
import json
import pathlib
import struct
import sys
import xml.etree.ElementTree as ET
import zipfile

folder = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("axml_evidence", folder / "apk-analysis" / "analyze_apk.py")
decoder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(decoder)
android = "{http://schemas.android.com/apk/res/android}"

def signature(name):
    if not name.upper().startswith("META-INF/"):
        return False
    tail = name[9:].upper()
    return "/" not in tail and (tail == "MANIFEST.MF" or tail.startswith("SIG-") or
                                tail.endswith((".SF", ".RSA", ".DSA", ".EC")))

def raw_data(path, entry):
    with open(path, "rb") as stream:
        stream.seek(entry.header_offset + 26)
        name, extra = struct.unpack("<HH", stream.read(4))
        offset = entry.header_offset + 30 + name + extra
        stream.seek(offset)
        return offset, hashlib.sha256(stream.read(entry.compress_size)).hexdigest()

original, produced = map(pathlib.Path, sys.argv[1:3])
report_path = pathlib.Path(sys.argv[3])
with zipfile.ZipFile(original) as source, zipfile.ZipFile(produced) as result:
    keep = {entry.filename: entry for entry in source.infolist()
            if entry.filename != "AndroidManifest.xml" and not signature(entry.filename)}
    actual = {entry.filename for entry in result.infolist()
              if entry.filename != "AndroidManifest.xml" and not signature(entry.filename)}
    assert set(keep) == actual, "Non-signature member names changed"
    for name, before in keep.items():
        after = result.getinfo(name)
        assert source.read(name) == result.read(name), name
        assert before.compress_type == after.compress_type, name
        assert raw_data(original, before)[1] == raw_data(produced, after)[1], name
    native = [entry for entry in result.infolist() if entry.filename.endswith(".so")]
    for entry in native:
        if entry.compress_type == zipfile.ZIP_STORED:
            assert raw_data(produced, entry)[0] % 16384 == 0, entry.filename
    data, text = decoder.parse_axml(result.read("AndroidManifest.xml"))
    root = ET.fromstring(text)
    assert root.attrib["package"] == "com.shihab.diplay"
    activities = root.findall("application/activity")
    for activity in activities:
        matched = [meta for meta in activity.findall("meta-data")
                   if meta.get(android + "name") == "META_DATA_MULTI_WINDOW_MODE"]
        assert len(matched) == 1 and matched[0].get(android + "value") == "1"
        assert activity.get(android + "resizeableActivity") == "true"
    assert len(activities) == 8
    report = {
        "apk": str(produced.resolve()), "bytes": produced.stat().st_size,
        "sha256": hashlib.sha256(produced.read_bytes()).hexdigest(),
        "package": root.attrib["package"], "version": root.get(android + "versionName"),
        "activities_configured": len(activities), "preserved_members": len(keep),
        "uncompressed_payloads_identical": True, "raw_compressed_payloads_identical": True,
        "native_libraries": len(native), "stored_native_libraries_16k_aligned": True,
        "processor_architectures": sorted({entry.filename.split("/")[1] for entry in native}),
    }
report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf8")
print(json.dumps(report, ensure_ascii=True))

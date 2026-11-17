"""Package reviewed source/dependencies; raw ADB runtime captures are never collected.

Run with --dry-run to validate and inspect the selection without replacing the ZIP.
The optional --manifest path writes the selected archive paths for delivery review.
"""

import argparse
import hashlib
import json
import pathlib
import xml.etree.ElementTree as ET
import zipfile

script_root = pathlib.Path(__file__).resolve().parent
work = script_root if (script_root / "src").is_dir() else script_root / "work"
workspace = work.parent
original_layout = (work / "source-package-readme.md").is_file()
user_docs = workspace / "outputs" if original_layout else work / "docs"


def safe_relative_name(name):
    if not isinstance(name, str) or not name or "\\" in name:
        raise ValueError(f"Unsafe relative source/archive path: {name!r}")
    path = pathlib.PurePosixPath(name)
    if (path.is_absolute() or ".." in path.parts or pathlib.PureWindowsPath(name).drive
            or path.as_posix() != name):
        raise ValueError(f"Unsafe relative source/archive path: {name!r}")
    return path


def read_source_overrides(path):
    document = json.loads(path.read_text(encoding="utf-8-sig")) if path else {}
    if not isinstance(document, dict):
        raise ValueError("Source overrides must be a flat archive-path to workspace-source-path mapping")
    for name, source in document.items():
        safe_relative_name(name)
        safe_relative_name(source)
        if name.startswith("__"):
            raise ValueError("Legacy prefix-member filters are not accepted; use the current flat frozen-input mapping")
    return document


def validate_install_acceptance(release, runtime, cleanup, review):
    if not all(isinstance(document, dict) for document in (release, runtime, cleanup, review)):
        raise ValueError("Installation acceptance inputs must be JSON objects")
    complete = release.get("runtimeAcceptanceComplete")
    if type(complete) is not bool:
        raise ValueError("Runtime acceptance completion must be an explicit boolean")
    runtime_result = runtime.get("result")
    remaining = runtime.get("remainingChecks", [])
    if not isinstance(remaining, list) or any(not isinstance(item, str) or not item.strip() for item in remaining):
        raise ValueError("Remaining runtime checks must be a list of explicit nonempty descriptions")
    if complete:
        if runtime_result != "passed" or remaining:
            raise ValueError("Completed runtime acceptance must pass without remaining checks")
    else:
        if runtime_result != "incomplete" or not remaining or runtime.get("failureScope") != "owned-test-environment":
            raise ValueError("Incomplete runtime acceptance must identify the owned test environment and remaining checks")
        artifacts = release.get("artifacts")
        android = artifacts.get("android") if isinstance(artifacts, dict) else None
        artifact_hash = android.get("sha256") if isinstance(android, dict) else None
        if not isinstance(artifact_hash, str) or not artifact_hash or runtime.get("finalCandidateSha256") != artifact_hash:
            raise ValueError("Incomplete runtime evidence must identify the exact final Android artifact")
    if cleanup.get("result") not in ("passed", "passed-owned-host-cleanup"):
        raise ValueError("Owned host cleanup must pass before source delivery")
    for name in ("ownedProcessesStopped", "ownedPortsClosed", "userAdbIdentityUnchanged"):
        if cleanup.get(name) is not True:
            raise ValueError("Owned host cleanup must explicitly confirm: " + name)
    if review.get("result") != "passed":
        raise ValueError("Installation code review must pass before source delivery")
    return {"runtimeAcceptanceComplete": complete, "runtimeResult": runtime_result, "remainingChecks": list(remaining)}


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--dry-run", action="store_true")
parser.add_argument("--output", type=pathlib.Path)
parser.add_argument("--manifest", type=pathlib.Path)
parser.add_argument("--source-overrides", type=pathlib.Path,
                    help="Exact reviewed input snapshots when the shared workspace has later concurrent edits")
parser.add_argument("--supplemental-overrides", type=pathlib.Path,
                    help="Reviewed Windows/document snapshots, without changing the Android build-input inventory")
args = parser.parse_args()
source_overrides = read_source_overrides(args.source_overrides)
supplemental_overrides = read_source_overrides(args.supplemental_overrides)
if source_overrides.keys() & supplemental_overrides.keys():
    raise ValueError("Supplemental snapshots must not replace frozen Android build inputs")
output = args.output or (workspace / "outputs" if original_layout else work / "dist") / "深蓝工具箱-源码.zip"
files = {}
current_version = "0.4.6"
current_android_code = 16
current_windows_version = "0.3.3"
current_dpi_version = "0.3.3"
current_release_folder = work / "shizuku-install-verification"
default_200_release_folder = work / "dpi-default-200-verification"
scale_release_folder = work / "dpi-scale-verification"
auto_scale_release_folder = work / "shizuku-auto-scale-verification"
landscape_release_folder = work / "force-landscape-verification"
connection_release_folder = work / "shizuku-connection-verification"

excluded_parts = {"bin", "obj", ".vs", ".git", ".packages", "__pycache__", "node_modules", ".android", "android-app-signing", "keys", "l06-keys", "private", "state", "tmp", "owned-env", "android-sdk", "connection-harness"}
secret_suffixes = {".keystore", ".jks", ".pfx", ".p12", ".pem", ".key", ".pk8", ".dpapi", ".db", ".sqlite", ".idsig", ".tmp", ".lock"}
secret_names = {"signing.json", "adbkey", "adbkey.pub", "adb_known_hosts.pb"}
fixture_names = {
    "src/Deepal.Toolbox.Tests/Fixtures/standalone-metadata.apk",
    "src/Deepal.Toolbox.Tests/Fixtures/requiredsplittypes.apk",
    "src/Deepal.Toolbox.Tests/Fixtures/requiredsplit.apk",
    "src/Deepal.Toolbox.Tests/Fixtures/required-play-splits.apk",
}
dex_names = {
    "src/Deepal.Toolbox.Core/Dpi/runtime.dex", "apk-editor-tests/Fixtures/base.dex",
    "apk-editor-tests/Fixtures/runtime-0.3.0.dex", "apk-editor-tests/Fixtures/runtime-0.3.1.dex",
    "apk-editor-tests/Fixtures/runtime-0.3.2.dex",
}


def add(path, name):
    path = pathlib.Path(path)
    if name in source_overrides:
        path = workspace / source_overrides[name]
    elif name in supplemental_overrides:
        path = workspace / supplemental_overrides[name]
    archive_path = safe_relative_name(name)
    if not path.is_file():
        return
    if any(part.lower() in excluded_parts for part in archive_path.parts):
        return
    if path.suffix.lower() in secret_suffixes or path.name.lower() in secret_names:
        raise ValueError(f"Private/generated file cannot be packaged: {name}")
    if path.suffix.lower() == ".apk" and name not in fixture_names:
        raise ValueError(f"Only the four owned source fixtures may be packaged as APK: {name}")
    if path.suffix.lower() == ".dex" and name not in dex_names:
        raise ValueError(f"Only the embedded runtime and exact owned test/upgrade DEX files may be packaged: {name}")
    if any(existing.casefold() == name.casefold() and existing != name for existing in files):
        raise ValueError(f"Case-insensitive archive path collision: {name}")
    source_path = path.resolve().relative_to(workspace.resolve())
    if any(part.lower() in excluded_parts for part in source_path.parts):
        raise ValueError(f"Private/generated source cannot be packaged: {name}")
    files[name] = path


def add_tree(folder, extensions, archive_prefix=None, extra_excluded=()):
    root = work / folder
    blocked = excluded_parts | set(extra_excluded)
    for path in root.rglob("*"):
        relative = path.relative_to(root)
        if any(part.lower() in blocked for part in relative.parts):
            continue
        if path.suffix.lower() in extensions:
            name = (pathlib.PurePosixPath(archive_prefix or folder) / relative.as_posix()).as_posix()
            add(path, name)


add_tree("src", {".cs", ".csproj", ".xaml", ".xml", ".manifest", ".props", ".md", ".png", ".ico"})
for name in ["src/Deepal.Toolbox.Core/Dpi/runtime.dex", "src/Deepal.Toolbox.Core/Dpi/runtime.sha256"]:
    add(work / name, name)
for name in fixture_names:
    add(work / name, name)

for folder, extensions in {
    "apk-analysis": {".py", ".cs", ".md", ".json", ".xml", ".diff", ".txt"},
    "signing-tests": {".cs", ".csproj", ".json", ".txt", ".md", ".java", ".ps1"},
    "adb-protocol-tests": {".cs", ".csproj", ".md"},
    "network-discovery-tests": {".cs", ".csproj", ".md"},
    "adb-facade-tests": {".cs", ".csproj", ".md"},
    "ipv6-endpoint-tests": {".cs", ".csproj", ".md"},
    "ipv6-discovery-tests": {".cs", ".csproj", ".md"},
    "apk-zip-compat-tests": {".cs", ".csproj", ".md"},
    "quick-install-tests": {".cs", ".csproj", ".md"},
    "quick-install-android-tests": {".md"},
    "apk-editor-tests": {".cs", ".csproj", ".md", ".xml", ".ps1"},
    "apk-editor-android-tests": {".md"},
    "dpi-runtime": {".java", ".md", ".ps1", ".xml"},
    "adb-bundle-verification": {".py", ".json", ".md", ".cs", ".csproj"},
    "ipv6-bundle-verification": {".json", ".md"},
    "adb-tools": {"", ".md", ".json", ".ps1", ".txt", ".properties", ".cpp", ".so", ".exe", ".dll", ".gz"},
}.items():
    add_tree(folder, extensions)
add(work / "apk-editor-tests/Fixtures/base.dex", "apk-editor-tests/Fixtures/base.dex")
add(work / "apk-editor-tests/Fixtures/runtime-0.3.0.dex", "apk-editor-tests/Fixtures/runtime-0.3.0.dex")
add(work / "apk-editor-tests/Fixtures/runtime-0.3.1.dex", "apk-editor-tests/Fixtures/runtime-0.3.1.dex")
add(work / "apk-editor-tests/Fixtures/runtime-0.3.2.dex", "apk-editor-tests/Fixtures/runtime-0.3.2.dex")
add(work / "dpi-runtime/static-verification.json", "dpi-runtime/static-verification.json")
add(work / "apk-editor-plan.md", "docs/apk-editor-plan.md")
add(work / "dpi-md3-plan.md", "docs/dpi-md3-plan.md")

# The Android-only 0.4.0 feature carries its small Java bridge and fixed public
# dependencies. Do not collect its build directories, journals or device dumps.
for folder in ["src", "tests", "licenses"]:
    add_tree("shizuku-auto-scale/" + folder, {".java", ".ps1", ".md", ".txt"})
for name in ["build.ps1", "test.ps1", "README.md", "dependencies.json", "autoscale-bridge.jar"]:
    add(work / "shizuku-auto-scale" / name, "shizuku-auto-scale/" + name)
for path in (work / "shizuku-auto-scale/deps").glob("*"):
    if path.suffix.lower() in {".aar", ".jar", ".pom"} or path.name.endswith(".java.reference"):
        add(path, "shizuku-auto-scale/deps/" + path.name)
add(work / "shizuku-auto-scale/deps/UserServiceRecord.java.reference",
    "shizuku-auto-scale/deps/UserServiceRecord.java.reference")
auto_scale_evidence = {
    "release-input.json", "report.md", "review.md", "runtime-observations.json",
    "android-apksigner.txt", "android-badging.txt", "build-fingerprints.json",
    "cleanup-summary.json", "delivery-autoscale.png", "delivery-autoscale-active.png",
    "runtime-review.md", "ui-review.md", "runtime-report.md", "host-final-green.log",
    "compiler-source-checksums.json", "verify-source-checksums.cs", "verify-package.py", "prepare-evidence.py",
}
for name in sorted(auto_scale_evidence):
    add(auto_scale_release_folder / name, "verification/shizuku-auto-scale/" + name)

# The independent installer reuses the reviewed public Shizuku dependencies and
# notices above. Collect source/test entry points only, never its build outputs,
# raw host logs, QA identities or the owned runtime environment.
for folder, extensions in [("src", {".java"}), ("tests", {".java", ".ps1"})]:
    add_tree("shizuku-apk-install/" + folder, extensions, extra_excluded={"build"})
for path in (work / "shizuku-apk-install/tests-ui").glob("*"):
    if path.suffix.lower() in {".cs", ".csproj", ".ps1", ".md"}:
        add(path, "shizuku-apk-install/tests-ui/" + path.name)
install_root_sources = {"build.ps1", "README.md", "design.md", "plan.md", "review.md", "apk-install-bridge.jar"}
for name in sorted(install_root_sources):
    add(work / "shizuku-apk-install" / name, "shizuku-apk-install/" + name)

install_evidence = {
    "report.md", "release-input.json", "runtime-observations.json", "cleanup-summary.json",
    "review-backend.md", "review-integration.md", "compiler-source-checksums.json",
    "android-apksigner.txt", "android-badging.txt", "host-java-green.log", "host-ui-green.log",
    "source-overrides.json", "frozen-inputs.json", "verify-release.py", "audit-source.py",
    "code-review-checks.json",
}
install_optional_evidence = {
    "delivery-install-local.png", "delivery-install-permission.png", "delivery-install-success.png",
}
for name in sorted(install_evidence | install_optional_evidence):
    add(current_release_folder / name, "verification/shizuku-install/" + name)

# The retained drawer has its own limited runtime scope. Preserve those reviewed
# conclusions without copying its private device records or claiming a new pass.
for name in ["report.md", "cleanup-summary.json", "review.md"]:
    add(work / "android-drawer-verification" / name, "verification/android-drawer/" + name)

# Owned probe source is useful for reproducing the narrow acceptance run. Its
# generated APK, private environment and QA helpers are not shipped.
add_tree("shizuku-install-verification/probe/src", {".java"},
         "shizuku-apk-install/qa-probes/src", extra_excluded={"build"})
for name in ["AndroidManifest.xml", "build.ps1", "README.md", "res/values/styles.xml"]:
    add(current_release_folder / "probe" / name, "shizuku-apk-install/qa-probes/" + name)

# Platform-API-only landscape module: ship its reproducible host tests and
# reviewed notes, never the cloned reference repository, SDK or raw device data.
for name in ["README.md", "design.md", "plan.md"]:
    add(work / "force-landscape" / name, "force-landscape/" + name)
for name in ["ForceLandscapeTests.csproj", "Program.cs", "red-controller.log",
             "red-owner-retention.log", "green-controller.log"]:
    add(work / "force-landscape/tests" / name, "force-landscape/tests/" + name)
for name in ["研究结论.md", "modern-rotation-control-MIT.txt"]:
    add(work / "force-landscape/reference" / name, "force-landscape/reference/" + name)
add_tree("force-landscape-verification/probe", {".java", ".xml"}, "force-landscape/qa-probes")
landscape_evidence = {
    "release-input.json", "report.md", "runtime-observations.json", "cleanup-summary.json",
    "review.md", "review-resolution.md", "android-apksigner.txt", "android-badging.txt", "android-manifest.txt",
    "build-fingerprints.json", "compiler-source-checksums.json", "verify-source-checksums.cs",
    "verify-package.py", "audit-source.py", "prepare-evidence.py", "freeze-inputs.py",
    "source-overrides.json", "qa-rotation-observation.md",
    "package-check.log", "source-checksum.log", "core-regression.log",
    "delivery-landscape.png", "delivery-portrait-probe-landscape.png",
}
for name in sorted(landscape_evidence):
    add(landscape_release_folder / name, "verification/force-landscape/" + name)

# Historical connection-fix evidence is an exact allowlist. The Android QA harness,
# raw captures, baseline copies, SDK and private/owned environment stay excluded.
connection_evidence = {
    "release-input.json", "fix-plan.md", "report.md", "runtime-observations.json", "cleanup-summary.json",
    "runtime-implementation.md", "runtime-freeze.json", "red-connection-lifecycle.txt",
    "green-connection-lifecycle.txt", "red-production-bridge.txt", "green-production-bridge.txt",
    "green-existing-host.txt", "android-apksigner.txt", "android-badging.txt", "android-manifest.txt",
    "build-fingerprints.json", "compiler-source-checksums.json", "verify-release.py", "audit-source.py",
    "sdk-contract/review.md", "sdk-contract/independent-runtime-review.md",
    "delivery-connected.png", "delivery-reconnected.png",
}
for name in sorted(connection_evidence):
    add(connection_release_folder / name, "verification/shizuku-connection/" + name)

# Historical 0.3.0 evidence: exact reviewed files only. Never collect raw device UI,
# app identities, generated APKs, QA keystores or runtime logs by directory glob.
editor_evidence = {
    "windows-editor-red.log", "windows-editor-green.log", "windows-publish.log", "android-publish.log",
    "android-app-apksigner.txt", "android-app-badging.txt", "android-package.json",
    "windows-core-match.json", "windows-assembly-metadata.log", "source-checksum-verification.json",
    "verify-release-static.py", "verify-source-checksums.cs", "final-code-review.md", "final-review-checks.json",
    "verify-installed.py", "windows-dpi-only-content.json", "windows-combined-content.json", "finish-delivery.py",
    "delivery-image-review.json",
    "delivery-summary.json", "report.md",
}
dpi_evidence = {
    "delivery-summary.json", "report.md", "stage1-final-summary.json",
    "combined-installed-content.json", "dpi-only-installed-content.json", "installed-apksigner.txt",
    "delivery-toolbox-editor.png", "delivery-target-dpi-dialog.png", "delivery-target-dpi-480.png",
}
editor_test_evidence = {
    "red.log", "red-payload.log", "green.log", "raw-string-red.log", "raw-string-green.log",
    "resource-alias-red.log", "resource-alias-green.log",
    "legacy-core.log", "legacy-manifest.log", "legacy-zip.log", "legacy-signing.log", "manifest-aapt2.txt",
}
for name in sorted(editor_evidence):
    add(work / "apk-editor-verification" / name, "verification/apk-editor/" + name)
for name in sorted(dpi_evidence):
    add(work / "dpi-runtime-verification" / name, "verification/dpi-runtime/" + name)
for name in sorted(editor_test_evidence):
    add(work / "apk-editor-tests" / name, "verification/apk-editor-tests/" + name)
for name in ["bundle-checks.json", "bundle-manifest.json"]:
    add(work / "apk-editor-bundle-verification" / name, "apk-editor-bundle-verification/" + name)

# Historical 0.3.1 MD3 reports retain their reviewed bytes and archive paths.
# Their successful results remain required historical evidence, not fresh 0.3.2 QA.
md3_release_evidence = {
    "release-input.json", "verify-release-static.py", "verify-installed.py", "verify-source-checksums.cs", "source_audit.py",
    "finish-release.py",
    "audit-final-source-0.3.0.py", "source-package-0.3.0-manifest.json", "source-package-0.3.0-audit.json",
    "windows-publish.log", "android-publish.log", "core-tests.log",
    "runtime-build.log", "runtime-upgrade-red.log", "probe-signing.log",
    "legacy-core.log", "legacy-manifest.log", "legacy-zip.log", "legacy-signing.log",
    "android-app-apksigner.txt", "android-app-badging.txt", "android-package.json", "windows-core-match.json",
    "windows-assembly-metadata.log", "source-checksum-verification.json", "release-static-checks.json",
    "bundle-checks.json", "bundle-manifest.json", "formal-installed-content.json", "formal-installed-apksigner.txt",
    "delivery-image-review.json", "delivery-summary.json", "report.md", "final-code-review.md", "review.md",
    "code-review-checks.json", "windows-preview.log", "source-checksum.log",
}
md3_evidence = {
    "delivery-summary.json", "report.md", "ui-observations.json", "design-review.md", "qa-plan.md",
    "delivery-md3-light.png", "delivery-md3-dark.png", "delivery-md3-input-error.png",
    "delivery-md3-portrait.png", "delivery-md3-small-window.png", "delivery-md3-target480.png",
}
for name in sorted(md3_release_evidence):
    add(work / "dpi-md3-release-verification" / name, "verification/dpi-md3-release/" + name)
for name in sorted(md3_evidence):
    add(work / "dpi-md3-verification" / name, "verification/dpi-md3/" + name)

# Historical 0.3.2 evidence is an exact allowlist. Never glob this directory: owned
# environments, raw UI/device logs, identities, QA keys and process arguments are
# deliberately kept outside the public source archive.
scale_release_evidence = {
    "release-input.json", "report.md", "review.md", "code-review-checks.json",
    "core-red.log", "core-green.log", "settings-red.log", "settings-green.log",
    "runtime-build.log", "probe-signing.log", "windows-publish.log", "android-publish.log",
    "windows-core-match.json", "android-package.json", "release-static-checks.json",
    "bundle-checks.json", "bundle-manifest.json", "android-app-apksigner.txt", "android-app-badging.txt",
    "ui-observations.json", "cleanup-summary.json", "delivery-scale-100.png", "delivery-scale-150.png",
    "delivery-scale-200.png", "delivery-scale-dark.png", "verify-release-static.py",
    "verify-runtime.py", "review-settings-red.log", "accessibility-red.log", "accessibility-green.log",
    "verify-source-checksums.cs", "source-checksum-verification.json", "source-checksum.log",
    "audit-source.py", "delivery-image-review.json",
}
scale_optional_evidence = {"delivery-scale-max.png"}
for name in sorted(scale_release_evidence | scale_optional_evidence):
    add(scale_release_folder / name, "verification/dpi-scale/" + name)

# The 200% first-use default has its own release inputs and narrow evidence.
# Retain all previous acceptance records at their published version boundaries.
default_200_release_evidence = {
    "release-input.json", "report.md", "runtime-build.log", "core-green.log", "settings-tests.log",
    "windows-publish.log", "android-publish.log", "verify-release.py", "release-checks.json",
    "verify-source-checksums.cs", "source-checksum-verification.json", "source-checksum.log",
    "bundle-checks.json", "bundle-manifest.json", "android-app-apksigner.txt", "android-app-badging.txt",
    "runtime-observations.json", "cleanup-summary.json", "review.md",
    "source-overrides.json", "android-source-provenance.json", "audit-delivery.py",
}
default_200_optional_evidence = {"core-red.log", "delivery-default-200.png"}
for name in sorted(default_200_release_evidence | default_200_optional_evidence):
    add(default_200_release_folder / name, "verification/dpi-default-200/" + name)

# These root files are reference copies. The manifest records their real source
# paths so restoration can put them beside work/, rather than pretending that
# this archive contains the locally installed SDKs expected by the root script.
for name in ["构建.ps1", "AGENTS.md", "项目交接.md"]:
    root_reference = workspace / name if original_layout else work / "docs/project-root" / name
    add(root_reference, "docs/project-root/" + name)
design_docs = workspace / "docs" if original_layout else work / "docs"
for name in [
    "superpowers/specs/2026-11-16-dpi-page-scale-design.md",
    "superpowers/plans/2026-11-16-dpi-page-scale.md",
]:
    add(design_docs / name, "docs/" + name)

# The reference APK/DEX and its full disassembly are not redistributed.
for name in ["analysis.md", "reference.manifest.xml", "reference.inventory.json", "method-index.json", "aapt2-badging.txt", "prepare.py", "index_dex.py"]:
    add(work / "l06-installer-analysis" / name, "l06-installer-analysis/" + name)

for name in [
    "design.md", "implementation-plan.md", "code-review.md", "android-code-review.md", "android-car-plan.md",
    "android-car-review.md", "l06-screen-research.md", "fluent-review.md", "fluent-v2-plan.md", "fluent-v2-review.md",
    "apk-signing-research.md", "winui-research.md", "android-research.md", "delivery-audit.md",
    "final-completion-review.md", "completion-audit.md", "adb-install-plan.md", "android-adb-implementation.md",
    "adb-code-review.md", "adb-delivery-audit.md", "adb-source-package-audit.md",
    "ipv6-support-plan.md", "ipv6-code-review.md", "ipv6-delivery-audit.md", "android-ipv6-implementation.md",
]:
    add(work / name, "docs/" + name)

for name in [
    "core-tests.log", "manifest-final-tests.log", "signing-final-tests.log", "windows-final-publish.log",
    "fluent-v2-publish.log", "android-car-publish.log", "example-verification.json", "example-apksig-verification.txt",
    "windows-runtime-modules.json", "source-rebuild-publish.log", "windows-adb-build.log", "windows-adb-publish.log",
    "android-adb-publish.log", "android-adb-build-report.json", "adb-runtime-delivery.json", "runtime-delivery.json",
    "adb-delivery-verification.json", "network-discovery-tests.log", "adb-facade-tests.log",
    "android-adb-signed-publish.log", "android-adb-release-cert.txt", "core-adb-regression.log",
    "android-adb-package-verification.json", "android-adb-final-badging.txt",
    "android-ipv6-build-report.json", "android-ipv6-signed-publish.log", "windows-ipv6-publish.log",
    "android-ipv6-release-cert.txt", "android-ipv6-package-verification.json", "android-ipv6-final-badging.txt",
    "fluent-ipv6-preview.log",
    "core-ipv6-regression.log", "ipv6-runtime-delivery.json",
]:
    add(work / name, "verification/" + name)

# These three logs have been inspected: test names, counts and compiler output only.
for name in ["final-results.log", "existing-core-tests.log", "core-release-build.log"]:
    add(work / "adb-protocol-tests" / name, "verification/adb-protocol/" + name)
for folder in ["adb-protocol-tests", "network-discovery-tests", "adb-facade-tests"]:
    add(work / folder / "delivery-final.log", "verification/" + folder + "/delivery-final.log")
for folder in ["network-discovery-tests", "adb-facade-tests"]:
    for name in ["final-results.log", "results.log", "review-results.log", "review-results-green.log", "README.md"]:
        add(work / folder / name, "verification/" + folder + "/" + name)

# IPv6 test logs below have been reviewed: fixtures, test names/counts and compiler
# output only. Keep exact filenames rather than collecting future arbitrary logs.
for folder, names in {
    "ipv6-endpoint-tests": ["red.log", "green.log", "summary.json", "README.md"],
    "ipv6-discovery-tests": ["red-feature.log", "red-behavior.log", "android-filter-red.log", "green-results.log", "summary.json", "README.md"],
}.items():
    for name in names:
        add(work / folder / name, "verification/" + folder + "/" + name)
for name in ["ipv6-final-28.log", "ipv6-red-green-summary.json"]:
    add(work / "network-discovery-tests" / name, "verification/network-discovery-tests/" + name)

# Never glob either ZIP compatibility verification directory. The full original
# metadata report has thousands of member records, and runtime captures may hold
# private file locations or identities. Only reviewed files are redistributed.
zip_compat_evidence = {
    "analyze_original_apk.py", "verify-payload.py", "verify-release-static.py",
    "original-apk-zip-summary.json", "original-apk-zip-summary.md", "zip-compat-review.md",
    "sample-red.json", "sample-red.log", "regression-red.log", "local-sentinel-red.log", "regression-green.log",
    "sample-windows.json", "sample-windows.log", "payload-windows.json", "windows-apksigner.txt",
    "android-app-apksigner.txt", "android-app-badging.txt", "android-package.json",
    "core-regression.log", "manifest-regression.log", "signing-regression.log", "windows-publish.log", "android-publish.log",
    "windows-core-match.json", "windows-assembly-metadata.log",
    "verify-source-checksums.cs", "source-checksum-verification.json", "artifact-integrity-checkpoint.json",
    "input-change-forensic.json", "input-change-forensic.md",
    "audit-script-restoration.json",
    "current-corrupt-input-rejected.json", "current-corrupt-input-rejected.log",
    "delivery-summary.json", "source-version-hashes.json", "build-summary.json", "report.md",
}
zip_android_evidence = {
    "delivery-summary.json", "report.md", "payload-android.json", "android-result-apksigner.txt",
}
for folder, archive_prefix, names in [
    ("apk-zip-compat-verification", "verification/apk-zip-compat", zip_compat_evidence),
    ("apk-zip-android-verification", "verification/apk-zip-android", zip_android_evidence),
]:
    for name in sorted(names):
        add(work / folder / name, archive_prefix + "/" + name)

# The bundle inventory is metadata only; never include its extracted DLLs/EXE.
for name in ["bundle-checks.json", "bundle-manifest.json", "README.md", "report.md"]:
    add(work / "apk-zip-bundle-verification" / name, "apk-zip-bundle-verification/" + name)

# Historical 0.2.3 shortcut evidence remains a separate exact allowlist.
quick_evidence = {
    "handoff-red.log", "handoff-green.log", "zip-regression.log", "core-regression.log",
    "manifest-regression.log", "facade-regression.log", "android-publish-candidate2.log",
    "windows-publish.log", "android-app-apksigner.txt", "android-app-badging.txt",
    "verify-installed.py",
    "verify-release-static.py", "verify-source-checksums.cs", "windows-core-match.json",
    "android-package.json", "windows-assembly-metadata.log", "source-checksum-verification.json",
    "code-review.md", "delivery-summary.json", "report.md",
}
for name in sorted(quick_evidence):
    add(work / "quick-install-verification" / name, "verification/quick-install/" + name)
for name in ["delivery-summary.json", "report.md", "qa-plan.md", "fixture-build.json",
             "handoff-content.json", "installed-content.json", "installed-apksigner.txt",
             "delivery-split-quick-install.png", "delivery-adb-quick-install.png"]:
    add(work / "quick-install-runtime-verification" / name, "verification/quick-install-runtime/" + name)
for name in ["build-fixture.ps1", "fixture/AndroidManifest.xml", "fixture/MainActivity.java", "fixture/DetailActivity.java"]:
    add(work / "quick-install-runtime-verification" / name, "quick-install-runtime-verification/" + name)
for name in ["bundle-checks.json", "bundle-manifest.json"]:
    add(work / "quick-install-bundle-verification" / name, "quick-install-bundle-verification/" + name)
for name in ["quick-install-red.log", "quick-install-green.log", "quick-install-close-red.log", "quick-install-source-red.log", "quick-install-compile-only.log"]:
    add(work / "fluent-preview" / name, "verification/quick-install-windows/" + name)
add(work / "quick-install-plan.md", "docs/quick-install-plan.md")

# ADB runtime preparation/UI files contain real ephemeral pairing codes and device
# identities. Never glob this directory. Only reviewed, sanitized reports are allowed.
for name in ["delivery-summary.json", "report.md", "delivery-android-home-light.png", "delivery-android-adb-light.png", "delivery-android-home-dark.png"]:
    add(work / "adb-install-verification" / name, "verification/adb-runtime/" + name)
for name in ["start-isolated-emulator.ps1", "stop-owned-processes.ps1", "ui-helpers.ps1", "build-probe.ps1", "probe/MainActivity.java", "probe/AndroidManifest.xml"]:
    add(work / "adb-install-verification" / name, "adb-install-verification/" + name)

# Never glob the IPv6 runtime directory. Raw captures may contain pairing codes,
# passwords or device identities. A new delivery image must be reviewed and added
# by exact filename here before packaging it.
for name in ["delivery-summary.json", "report.md", "delivery-android-home-light.png", "delivery-android-adb-light.png", "delivery-android-home-dark.png", "delivery-ipv6-only-fixture-detail.png"]:
    add(work / "ipv6-runtime-verification" / name, "verification/ipv6-runtime/" + name)
for name in ["build-fixture.ps1", "fixture/Ipv6OnlyFixture.java", "fixture/start-fixture.sh"]:
    add(work / "ipv6-runtime-verification" / name, "ipv6-runtime-verification/" + name)

# Historical conclusions remain readable, but their raw UI dumps, arbitrary
# screenshots, logcat, process inventories and port captures are not redistributed.
historical_evidence = {
    "android-verification": {
        "verification-summary.json", "independent-payload-verification.json", "produced-apk.json", "toolbox-apk.json",
        "produced-apk-signature-v1.txt", "produced-apk-signature.txt", "produced-manifest.txt",
        "root-apksig-verification.txt", "root-toolbox-apksig.txt", "toolbox-signature.txt",
    },
    "android-car-verification": {
        "summary.json", "candidate1-dialog-defect.md", "candidate1-high-dpi-failure.md",
        "baseline-log-check.json", "candidate2-cold-preferences.json", "candidate2-log-check.json",
        "candidate2-independent-apk-files.json", "candidate2-independent-signature-manifest-summary.json",
        "final-native-package-check.json", "final4-independent-apk-files.json", "final4-log-check.json",
        "final4-independent-signature-manifest-summary.json", "result-resave-preservation.json",
        "ui-bounds-measurements.json", "final-system-density.txt", "final4-system-density.txt",
        "final-toolbox-signature.txt", "final4-toolbox-signature.txt", "final4-produced-manifest.txt",
        "final4-produced-signature-v1.txt", "final4-produced-signature-v2.txt",
        "DiPlay-car-dpi1280-produced-manifest.txt", "DiPlay-car-dpi1280-produced-signature-v1.txt",
        "DiPlay-car-dpi1280-produced-signature-v2.txt",
    },
    "windows-verification": {
        "gui-acceptance-summary.json", "gui-apksig-summary.json", "gui-content-verification.json",
        "gui-apksig-api18.txt", "gui-apksig-api24.txt", "gui-manifest-details.xml",
        "gui-zip-preservation.json", "gui-zip-preservation.txt",
    },
}
for folder, archive_prefix in [("android-verification", "verification/android"), ("android-car-verification", "verification/android-car"), ("windows-verification", "verification/windows")]:
    for name in sorted(historical_evidence[folder]):
        add(work / folder / name, archive_prefix + "/" + name)

for name in ["run-tests.ps1", "App.test.cs", "RegressionHost.cs", "TestHostExtensions.cs", "summary.json", "report.md", "source-snapshot.json"]:
    add(work / "ui-tests" / name, "ui-tests/" + name)
for name in ["production/result.json", "production/build.log", "close-containment-attempt.trace.json", "copied-component-hashes.json"]:
    add(work / "ui-tests" / "output" / name, "verification/ui-components/" + name)
for path in (work / "fluent-preview").glob("*"):
    if path.suffix.lower() in {".cs", ".ps1", ".md"}:
        add(path, "fluent-preview/" + path.name)
preview_release = default_200_release_folder / "release-input.json"
if preview_release.is_file():
    expected_run = json.loads(preview_release.read_text(encoding="utf-8-sig"))["windowsPreviewRun"]
    if len(safe_relative_name(expected_run).parts) != 1:
        raise ValueError("The frozen Windows preview run must be a single reviewed run identifier")
    preview_output = (work / "fluent-preview/output" / expected_run).resolve()
    preview_output.relative_to((work / "fluent-preview/output").resolve())
    current_release = current_release_folder / "release-input.json"
    if current_release.is_file() and json.loads(current_release.read_text(encoding="utf-8-sig"))["windowsPreviewRun"] != expected_run:
        raise ValueError("The installation release must retain the verified Windows/DPI 0.3.3 preview run")
    for path in preview_output.glob("*"):
        if path.suffix.lower() in {".json", ".png", ".log"}:
            add(path, "verification/fluent-preview/" + path.name)

# Retain earlier published preview runs without rewriting the frozen path strings
# inside their reports and source snapshots.
for old_release, archive_prefix in [
    (work / "apk-editor-verification/delivery-summary.json", "verification/fluent-preview-0.3.0/"),
    (work / "dpi-md3-release-verification/release-input.json", "verification/fluent-preview-0.3.1/"),
    (scale_release_folder / "release-input.json", "verification/fluent-preview-0.3.2/"),
]:
    if old_release.is_file():
        old_run = json.loads(old_release.read_text(encoding="utf-8-sig"))["windowsPreviewRun"]
        for path in (work / "fluent-preview/output" / old_run).glob("*"):
            if path.suffix.lower() in {".json", ".png", ".log"}:
                add(path, archive_prefix + path.name)

for name in ["verify-apk-result.py", "build-android.ps1", "package-source.py", "audit-final-source.py"]:
    add(work / name, name)
add(work / ("source-package-readme.md" if original_layout else "README.md"), "README.md")
for path in user_docs.glob("*.md"):
    add(path, "docs/" + path.name)

# A complete frozen input map can contain production members that no longer
# exist in the concurrently edited checkout. Add those reviewed members by their
# logical archive path rather than using the old Android prefix-member filter.
production_source_extensions = {".cs", ".csproj", ".xaml", ".xml", ".manifest", ".props", ".md", ".png", ".ico"}
for name, source in sorted(source_overrides.items()):
    path = pathlib.PurePosixPath(name)
    is_platform_source = name.startswith(("src/Deepal.Toolbox.Core/", "src/Deepal.Toolbox.Android/"))
    is_install_java = name.startswith("shizuku-apk-install/src/") and path.suffix.lower() == ".java"
    is_runtime_resource = name in {"src/Deepal.Toolbox.Core/Dpi/runtime.dex", "src/Deepal.Toolbox.Core/Dpi/runtime.sha256"}
    if ((is_platform_source and path.suffix.lower() in production_source_extensions)
            or is_install_java or is_runtime_resource or name == "shizuku-apk-install/apk-install-bridge.jar"):
        add(workspace / source, name)

# Both platform csproj files use ../../adb-tools. Fail before writing an incomplete
# source archive if a dependency is missing, including its bundled notice/source gap.
required = {
    "adb-tools/windows/adb.exe", "adb-tools/windows/AdbWinApi.dll", "adb-tools/windows/AdbWinUsbApi.dll",
    "adb-tools/windows/libwinpthread-1.dll", "adb-tools/windows/NOTICE.txt", "adb-tools/windows/source.properties",
    "adb-tools/android/arm64-v8a/libadb.so", "adb-tools/android/x86_64/libadb.so",
    "adb-tools/licenses/LADB-native-Apache-2.0.txt", "adb-tools/licenses/Google-platform-tools-34.0.0-NOTICE.txt",
    "adb-tools/licenses/Google-platform-tools-36.0.0-NOTICE.txt", "adb-tools/licenses/SOURCE-GAPS.md", "adb-tools/deps.json",
} | fixture_names
required |= {
    "apk-zip-compat-tests/ApkZipCompatTests.csproj", "apk-zip-compat-tests/Program.cs",
    "verification/apk-zip-compat/analyze_original_apk.py", "verification/apk-zip-compat/verify-payload.py",
    "verification/apk-zip-compat/verify-release-static.py", "verification/apk-zip-compat/windows-core-match.json",
    "verification/apk-zip-compat/windows-assembly-metadata.log",
    "verification/apk-zip-compat/core-regression.log", "verification/apk-zip-compat/manifest-regression.log",
    "verification/apk-zip-compat/signing-regression.log",
    "verification/apk-zip-compat/original-apk-zip-summary.json",
    "verification/apk-zip-compat/original-apk-zip-summary.md",
    "verification/apk-zip-compat/regression-green.log", "verification/apk-zip-compat/sample-windows.json",
    "verification/apk-zip-compat/payload-windows.json", "verification/apk-zip-compat/windows-apksigner.txt",
    "verification/apk-zip-compat/android-app-apksigner.txt", "verification/apk-zip-compat/android-app-badging.txt",
    "verification/apk-zip-compat/android-package.json", "verification/apk-zip-compat/delivery-summary.json",
    "verification/apk-zip-android/delivery-summary.json", "verification/apk-zip-android/report.md",
    "verification/apk-zip-android/payload-android.json", "verification/apk-zip-android/android-result-apksigner.txt",
    "apk-zip-bundle-verification/bundle-checks.json", "apk-zip-bundle-verification/bundle-manifest.json",
    "docs/APK兼容修复说明.md", "audit-final-source.py",
}
required |= {
    "quick-install-tests/QuickInstallTests.csproj", "quick-install-tests/Program.cs",
    "verification/quick-install/delivery-summary.json", "verification/quick-install/handoff-green.log",
    "verification/quick-install/android-package.json", "verification/quick-install/windows-core-match.json",
    "verification/quick-install/source-checksum-verification.json",
    "verification/quick-install-runtime/delivery-summary.json", "verification/quick-install-runtime/report.md",
    "verification/fluent-preview/summary.json", "verification/fluent-preview/report.json",
    "quick-install-bundle-verification/bundle-checks.json",
}
required |= {
    "src/Deepal.Toolbox.Core/Dpi/runtime.dex", "src/Deepal.Toolbox.Core/Dpi/runtime.sha256",
    "apk-editor-tests/ApkEditorTests.csproj", "apk-editor-tests/Program.cs", "apk-editor-tests/Fixtures/base.dex",
    "dpi-runtime/src/dev/deepal/apk/dpi/v1/Bootstrap.java", "dpi-runtime/build.ps1",
    "verification/apk-editor/delivery-summary.json", "verification/apk-editor/final-code-review.md",
    "verification/apk-editor/final-review-checks.json", "verification/apk-editor/report.md",
    "verification/apk-editor/delivery-image-review.json",
    "verification/apk-editor/verify-installed.py", "verification/apk-editor/windows-dpi-only-content.json",
    "verification/apk-editor/windows-combined-content.json",
    "verification/apk-editor/android-package.json", "verification/apk-editor/windows-core-match.json",
    "verification/apk-editor/source-checksum-verification.json", "verification/apk-editor/windows-assembly-metadata.log",
    "verification/apk-editor/android-app-apksigner.txt", "verification/apk-editor/android-app-badging.txt",
    "verification/apk-editor-tests/green.log", "verification/apk-editor-tests/legacy-core.log",
    "verification/apk-editor-tests/resource-alias-red.log", "verification/apk-editor-tests/resource-alias-green.log",
    "verification/apk-editor-tests/legacy-manifest.log", "verification/apk-editor-tests/legacy-zip.log",
    "verification/apk-editor-tests/legacy-signing.log", "dpi-runtime/static-verification.json",
    "verification/dpi-runtime/delivery-summary.json", "verification/dpi-runtime/report.md",
    "verification/dpi-runtime/stage1-final-summary.json", "verification/dpi-runtime/installed-apksigner.txt",
    "verification/dpi-runtime/combined-installed-content.json", "verification/dpi-runtime/dpi-only-installed-content.json",
    "verification/dpi-runtime/delivery-toolbox-editor.png", "verification/dpi-runtime/delivery-target-dpi-dialog.png",
    "verification/dpi-runtime/delivery-target-dpi-480.png", "verification/fluent-preview/source-snapshot.json",
    "apk-editor-bundle-verification/bundle-checks.json", "apk-editor-bundle-verification/bundle-manifest.json",
}
required |= {
    "apk-editor-tests/Fixtures/runtime-0.3.0.dex",
    "verification/dpi-md3-release/release-input.json", "verification/dpi-md3-release/verify-release-static.py",
    "verification/dpi-md3-release/verify-installed.py", "verification/dpi-md3-release/source_audit.py",
    "verification/dpi-md3-release/audit-final-source-0.3.0.py", "verification/dpi-md3-release/core-tests.log",
    "verification/dpi-md3-release/source-package-0.3.0-manifest.json", "verification/dpi-md3-release/source-package-0.3.0-audit.json",
    "verification/dpi-md3-release/android-app-apksigner.txt", "verification/dpi-md3-release/android-app-badging.txt",
    "verification/dpi-md3-release/android-package.json", "verification/dpi-md3-release/windows-core-match.json",
    "verification/dpi-md3-release/windows-assembly-metadata.log", "verification/dpi-md3-release/source-checksum-verification.json",
    "verification/dpi-md3-release/release-static-checks.json", "verification/dpi-md3-release/bundle-checks.json",
    "verification/dpi-md3-release/bundle-manifest.json", "verification/dpi-md3-release/formal-installed-content.json",
    "verification/dpi-md3-release/formal-installed-apksigner.txt", "verification/dpi-md3-release/delivery-image-review.json",
    "verification/dpi-md3-release/delivery-summary.json", "verification/dpi-md3-release/report.md",
    "verification/dpi-md3-release/review.md", "verification/dpi-md3-release/code-review-checks.json", "docs/dpi-md3-plan.md",
    "verification/dpi-md3/delivery-summary.json", "verification/dpi-md3/report.md", "verification/dpi-md3/ui-observations.json",
    "verification/dpi-md3/delivery-md3-light.png", "verification/dpi-md3/delivery-md3-dark.png",
    "verification/dpi-md3/delivery-md3-input-error.png", "verification/dpi-md3/delivery-md3-portrait.png",
    "verification/dpi-md3/delivery-md3-small-window.png", "verification/dpi-md3/delivery-md3-target480.png",
}
required |= {
    "apk-editor-tests/Fixtures/runtime-0.3.1.dex",
    "apk-editor-tests/Fixtures/runtime-0.3.2.dex",
    "dpi-runtime/src/dev/deepal/apk/dpi/v1/MaterialDpiDialog.java",
    "dpi-runtime/src/dev/deepal/apk/dpi/v1/DpiSettings.java",
    "dpi-runtime/tests/DpiSettingsTest.java", "dpi-runtime/test-settings.ps1",
    "docs/superpowers/specs/2026-11-16-dpi-page-scale-design.md",
    "docs/superpowers/plans/2026-11-16-dpi-page-scale.md",
    "docs/project-root/构建.ps1", "docs/project-root/AGENTS.md", "docs/project-root/项目交接.md",
    "verification/fluent-preview-0.3.1/summary.json", "verification/fluent-preview-0.3.1/report.json",
    "verification/fluent-preview-0.3.1/source-snapshot.json",
    "verification/fluent-preview-0.3.2/summary.json", "verification/fluent-preview-0.3.2/report.json",
    "verification/fluent-preview-0.3.2/source-snapshot.json",
}
required |= {"verification/dpi-scale/" + name for name in scale_release_evidence}
required |= {"verification/dpi-default-200/" + name for name in default_200_release_evidence}
required |= {"verification/shizuku-auto-scale/" + name for name in auto_scale_evidence}
required |= {"verification/force-landscape/" + name for name in landscape_evidence}
required |= {"verification/shizuku-connection/" + name for name in connection_evidence}
required |= {"verification/shizuku-install/" + name for name in install_evidence}
required |= {"shizuku-apk-install/" + name for name in install_root_sources}
required |= {
    "src/Deepal.Toolbox.Android/Modules/ApkInstallBridge.cs",
    "src/Deepal.Toolbox.Android/Modules/ApkInstallState.cs",
    "src/Deepal.Toolbox.Android/Modules/LocalInstallOperation.cs",
    "src/Deepal.Toolbox.Android/Modules/BoundedInstallCalls.cs",
    "src/Deepal.Toolbox.Android/Modules/AdbInstallPage.cs",
    "shizuku-apk-install/src/dev/deepal/toolbox/installer/ApkInstallBridge.java",
    "shizuku-apk-install/src/dev/deepal/toolbox/installer/InstallerUserService.java",
    "shizuku-apk-install/src/dev/deepal/toolbox/installer/InstallSession.java",
    "shizuku-apk-install/src/dev/deepal/toolbox/installer/InstallJob.java",
    "shizuku-apk-install/src/dev/deepal/toolbox/installer/PmProcessRunner.java",
    "shizuku-apk-install/tests/run.ps1", "shizuku-apk-install/tests/run-bridge.ps1",
    "shizuku-apk-install/tests-ui/ApkInstallStateTests.csproj",
    "shizuku-apk-install/tests-ui/Program.cs", "shizuku-apk-install/tests-ui/LocalInstallOperationTests.cs",
    "shizuku-apk-install/tests-ui/run.ps1", "shizuku-apk-install/tests-ui/README.md",
    "shizuku-auto-scale/licenses/Shizuku-API-LICENSE.txt", "shizuku-auto-scale/licenses/Apache-2.0.txt",
    "shizuku-auto-scale/deps/UserServiceRecord.java.reference",
    "docs/Shizuku本机安装-使用说明.md",
}
required |= {
    "force-landscape/README.md", "force-landscape/design.md", "force-landscape/plan.md",
    "force-landscape/tests/ForceLandscapeTests.csproj", "force-landscape/tests/Program.cs",
    "force-landscape/reference/modern-rotation-control-MIT.txt",
    "src/Deepal.Toolbox.Android/Modules/ForceLandscapePage.cs",
    "src/Deepal.Toolbox.Android/Modules/ForceLandscapeService.cs",
    "src/Deepal.Toolbox.Android/Modules/ForceLandscapeState.cs",
    "src/Deepal.Toolbox.Android/Modules/LandscapeLockController.cs",
    "src/Deepal.Toolbox.Android/Modules/LandscapeLockOwnership.cs",
    "src/Deepal.Toolbox.Android/Resources/drawable/ic_landscape.xml",
    "docs/强制锁定横屏-使用说明.md",
}
required |= {
    "src/Deepal.Toolbox.Android/Modules/AutoScalePage.cs",
    "src/Deepal.Toolbox.Android/Modules/AutoScaleBridge.cs",
    "src/Deepal.Toolbox.Android/Modules/AutoScaleModels.cs",
    "shizuku-auto-scale/build.ps1", "shizuku-auto-scale/autoscale-bridge.jar",
    "shizuku-auto-scale/deps/api-13.1.5.aar", "shizuku-auto-scale/deps/provider-13.1.5.aar",
    "shizuku-auto-scale/deps/aidl-13.1.5.aar", "shizuku-auto-scale/deps/shared-13.1.5.aar",
    "shizuku-auto-scale/src/dev/deepal/toolbox/autoscale/ConnectionState.java",
    "shizuku-auto-scale/tests/connection/ConnectionStateTests.java",
    "shizuku-auto-scale/tests/bridge/dev/deepal/toolbox/autoscale/BridgeConnectionTests.java",
    "shizuku-auto-scale/tests/run-connection.ps1", "shizuku-auto-scale/tests/run-bridge-connection.ps1",
}
missing = required - files.keys()
if missing:
    raise FileNotFoundError("Source package dependencies are missing: " + ", ".join(sorted(missing)))
if not args.source_overrides:
    raise ValueError("The installation release requires --source-overrides with its complete reviewed frozen inputs")
if read_source_overrides(files["verification/shizuku-install/source-overrides.json"]) != source_overrides:
    raise ValueError("The selected installation source-overrides evidence differs from the supplied flat mapping")
unused_overrides = source_overrides.keys() - files.keys()
if unused_overrides:
    raise ValueError("Frozen source mappings were not collected: " + ", ".join(sorted(unused_overrides)))
unused_supplemental = supplemental_overrides.keys() - files.keys()
if unused_supplemental:
    raise ValueError("Supplemental source mappings were not collected: " + ", ".join(sorted(unused_supplemental)))
frozen_production = {
    name for name in files
    if name.startswith(("src/Deepal.Toolbox.Core/", "src/Deepal.Toolbox.Android/", "shizuku-apk-install/src/"))
    or name == "shizuku-apk-install/apk-install-bridge.jar"
}
unfrozen_production = frozen_production - source_overrides.keys()
if unfrozen_production:
    raise ValueError("Current Core/Android/installer inputs are not frozen: " + ", ".join(sorted(unfrozen_production)))
for name in ["verification/dpi-md3-release/delivery-summary.json", "verification/dpi-md3/delivery-summary.json", "verification/dpi-md3/ui-observations.json"]:
    evidence = json.loads(files[name].read_text(encoding="utf-8-sig"))
    if evidence.get("result") != "passed":
        raise ValueError(f"Historical MD3 evidence has not passed: {name}: {evidence.get('result')}")
scale_input = json.loads(files["verification/dpi-scale/release-input.json"].read_text(encoding="utf-8-sig"))
if scale_input["applicationVersion"] != "0.3.2" or scale_input["androidVersionCode"] != 9:
    raise ValueError("Historical DPI/Windows release input is not the frozen 0.3.2/code9")
auto_scale_input = json.loads(files["verification/shizuku-auto-scale/release-input.json"].read_text(encoding="utf-8-sig"))
if (auto_scale_input["applicationVersion"] != "0.4.0"
        or auto_scale_input["androidVersionCode"] != 10
        or auto_scale_input["windowsApplicationVersion"] != "0.3.2"):
    raise ValueError("Historical auto-scale release input does not match frozen Android 0.4.0/code10 and Windows 0.3.2")
auto_scale_qa = json.loads(files["verification/shizuku-auto-scale/runtime-observations.json"].read_text(encoding="utf-8-sig"))
auto_scale_cleanup = json.loads(files["verification/shizuku-auto-scale/cleanup-summary.json"].read_text(encoding="utf-8-sig"))
if auto_scale_qa.get("result") != "passed" or auto_scale_cleanup.get("result") != "passed":
    raise ValueError("Auto-scale runtime acceptance and owned-environment cleanup must pass before source delivery")
historical_bridge = {"bytes": 37470, "sha256": "e271b6416f67adf94eac5044f1cb46fbb8a9d34f15c15365e76281e13435013c"}
if auto_scale_input["autoScaleBridge"] != historical_bridge:
    raise ValueError("Historical auto-scale bridge differs from frozen Android 0.4.0")
landscape_input = json.loads(files["verification/force-landscape/release-input.json"].read_text(encoding="utf-8-sig"))
if (landscape_input["applicationVersion"] != "0.4.1"
        or landscape_input["androidVersionCode"] != 11
        or landscape_input["windowsApplicationVersion"] != "0.3.2"):
    raise ValueError("Historical landscape release input does not match frozen Android 0.4.1/code11 and Windows 0.3.2")
if landscape_input["autoScaleBridge"] != historical_bridge:
    raise ValueError("Landscape release unexpectedly changed the frozen auto-scale bridge")
for name in ["runtime-observations.json", "cleanup-summary.json"]:
    observation = json.loads(files["verification/force-landscape/" + name].read_text(encoding="utf-8-sig"))
    if observation.get("result") != "passed":
        raise ValueError("Landscape acceptance and owned-environment cleanup must pass: " + name)
connection_input = json.loads(files["verification/shizuku-connection/release-input.json"].read_text(encoding="utf-8-sig"))
if (connection_input["applicationVersion"] != "0.4.2"
        or connection_input["androidVersionCode"] != 12
        or connection_input["windowsApplicationVersion"] != "0.3.2"):
    raise ValueError("Historical connection release input does not match Android 0.4.2/code12 and Windows 0.3.2")
auto_scale_jar = files["shizuku-auto-scale/autoscale-bridge.jar"].read_bytes()
if connection_input["autoScaleBridge"] != {"bytes": len(auto_scale_jar), "sha256": hashlib.sha256(auto_scale_jar).hexdigest()}:
    raise ValueError("Packaged auto-scale bridge differs from the verified connection-fix release")
if connection_input["runtimeDex"] != scale_input["runtimeDex"]:
    raise ValueError("Connection fix unexpectedly changed the frozen APK DPI component")
for name in ["runtime-observations.json", "cleanup-summary.json"]:
    observation = json.loads(files["verification/shizuku-connection/" + name].read_text(encoding="utf-8-sig"))
    if observation.get("result") != "passed":
        raise ValueError("Connection acceptance and owned-environment cleanup must pass: " + name)
default_200_input = json.loads(files["verification/dpi-default-200/release-input.json"].read_text(encoding="utf-8-sig"))
if (default_200_input["schemaVersion"] != 1
        or default_200_input["applicationVersion"] != "0.4.3"
        or default_200_input["androidVersionCode"] != 13
        or default_200_input["windowsApplicationVersion"] != "0.3.3"
        or default_200_input["dpiRuntimeVersion"] != "0.3.3"):
    raise ValueError("Historical DPI default input does not match frozen Android 0.4.3/code13 and Windows/DPI 0.3.3")
if default_200_input["autoScaleBridge"] != connection_input["autoScaleBridge"]:
    raise ValueError("Historical DPI default release unexpectedly changed the frozen 0.4.2 auto-scale bridge")
release_input = json.loads(files["verification/shizuku-install/release-input.json"].read_text(encoding="utf-8-sig"))
if (release_input["schemaVersion"] != 1
        or release_input["applicationVersion"] != current_version
        or release_input["androidVersionCode"] != current_android_code
        or release_input["windowsApplicationVersion"] != current_windows_version
        or release_input["dpiRuntimeVersion"] != current_dpi_version):
    raise ValueError("Current release input does not match Android 0.4.6/code16 and Windows/DPI 0.3.3")
if release_input["autoScaleBridge"] != connection_input["autoScaleBridge"]:
    raise ValueError("The installation release unexpectedly changed the frozen auto-scale bridge")
if release_input["runtimeDex"] != default_200_input["runtimeDex"]:
    raise ValueError("The installation release unexpectedly changed the frozen DPI 0.3.3 runtime")
if (release_input["windowsPreviewRun"] != default_200_input["windowsPreviewRun"]
        or release_input["artifacts"]["windows"] != default_200_input["artifacts"]["windows"]):
    raise ValueError("The installation release must retain the frozen Windows 0.3.3 artifact and preview")
install_jar = files["shizuku-apk-install/apk-install-bridge.jar"].read_bytes()
if release_input["installBridge"] != {"bytes": len(install_jar), "sha256": hashlib.sha256(install_jar).hexdigest()}:
    raise ValueError("Packaged installation bridge differs from the verified release input")
install_runtime = json.loads(files["verification/shizuku-install/runtime-observations.json"].read_text(encoding="utf-8-sig"))
install_cleanup = json.loads(files["verification/shizuku-install/cleanup-summary.json"].read_text(encoding="utf-8-sig"))
install_review = json.loads(files["verification/shizuku-install/code-review-checks.json"].read_text(encoding="utf-8-sig"))
install_acceptance = validate_install_acceptance(release_input, install_runtime, install_cleanup, install_review)
android_project = ET.fromstring(files["src/Deepal.Toolbox.Android/Deepal.Toolbox.Android.csproj"].read_bytes())
windows_project = ET.fromstring(files["src/Deepal.Toolbox.App/Deepal.Toolbox.App.csproj"].read_bytes())
if (android_project.findtext(".//ApplicationVersion") != str(current_android_code)
        or android_project.findtext(".//ApplicationDisplayVersion") != current_version
        or windows_project.findtext(".//Version") != current_windows_version):
    raise ValueError("Packaged platform project versions differ from the current release input")
if not any(item.get("Include", "").replace("\\", "/").endswith("shizuku-apk-install/apk-install-bridge.jar")
           for item in android_project.findall(".//AndroidLibrary")):
    raise ValueError("Packaged Android project does not reference the independent installation bridge")
for platform in ["android", "windows"]:
    artifact = release_input["artifacts"][platform]
    safe_relative_name(artifact["path"])
    artifact_path = (workspace / artifact["path"]).resolve()
    artifact_path.relative_to(workspace.resolve())
    if artifact_path.name != artifact["fileName"]:
        raise ValueError("Release artifact filename differs from its reviewed input: " + platform)
    data = artifact_path.read_bytes()
    if {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()} != {key: artifact[key] for key in ["bytes", "sha256"]}:
        raise ValueError("Release artifact differs from its reviewed input: " + platform)
runtime_bytes = files["src/Deepal.Toolbox.Core/Dpi/runtime.dex"].read_bytes()
runtime_hash = hashlib.sha256(runtime_bytes).hexdigest()
if release_input["runtimeDex"] != {"bytes": len(runtime_bytes), "sha256": runtime_hash}:
    raise ValueError("Current embedded runtime does not match frozen release input")
if files["src/Deepal.Toolbox.Core/Dpi/runtime.sha256"].read_text(encoding="utf-8-sig").strip().lower() != runtime_hash:
    raise ValueError("Current embedded runtime DEX and SHA256 resources are not synchronized")
preview_summary = json.loads(files["verification/fluent-preview/summary.json"].read_text(encoding="utf-8-sig"))
if preview_summary["runId"] != release_input["windowsPreviewRun"]:
    raise ValueError("Selected Windows preview summary does not match frozen release input")
historical_preview = json.loads(files["verification/fluent-preview-0.3.2/summary.json"].read_text(encoding="utf-8-sig"))
if historical_preview["runId"] != scale_input["windowsPreviewRun"]:
    raise ValueError("Archived Windows 0.3.2 preview differs from its frozen release input")
legacy_runtime = files["apk-editor-tests/Fixtures/runtime-0.3.0.dex"].read_bytes()
if len(legacy_runtime) != 27080 or hashlib.sha256(legacy_runtime).hexdigest() != "0e285b44858b39d475a4ac49e1c38be3fb8601007a388568ae85c09ed2c6b2fe":
    raise ValueError("Owned 0.3.0 upgrade DEX fixture differs from its frozen historical runtime")
legacy031_runtime = files["apk-editor-tests/Fixtures/runtime-0.3.1.dex"].read_bytes()
if len(legacy031_runtime) != 40464 or hashlib.sha256(legacy031_runtime).hexdigest() != "57a5634e862ce62282ea08f66aa56484a15eb4448496f6b14eacaf977065e48c":
    raise ValueError("Owned 0.3.1 upgrade DEX fixture differs from its frozen historical runtime")
legacy032_runtime = files["apk-editor-tests/Fixtures/runtime-0.3.2.dex"].read_bytes()
legacy032_fingerprint = {"bytes": len(legacy032_runtime), "sha256": hashlib.sha256(legacy032_runtime).hexdigest()}
if legacy032_fingerprint != {"bytes": 44976, "sha256": "68bc6adfa40fcbc0fc1c4b37f44e7b961d122d7c697d4d1ab57fd69c284201f1"}:
    raise ValueError("Owned 0.3.2 upgrade DEX fixture differs from its frozen historical runtime")
if legacy032_fingerprint != scale_input["runtimeDex"]:
    raise ValueError("Historical DPI/Windows release input differs from its exact 0.3.2 runtime fixture")

original_summary = json.loads(files["verification/apk-zip-compat/original-apk-zip-summary.json"].read_text(encoding="utf-8-sig"))
if original_summary["source"]["path"] != "netease.apk" or any(
    "/" in value or "\\" in value for value in original_summary.get("reports", [])
):
    raise ValueError("Original APK summary must use reviewed basenames, not private absolute paths")

selected = [
    {"path": name, "source": path.resolve().relative_to(workspace.resolve()).as_posix(),
     "bytes": path.stat().st_size, "sha256": hashlib.sha256(path.read_bytes()).hexdigest()}
    for name, path in sorted(files.items())
]
summary = {
    "schemaVersion": 8,
    "applicationVersion": current_version,
    "androidVersionCode": current_android_code,
    "windowsApplicationVersion": current_windows_version,
    "dpiRuntimeVersion": current_dpi_version,
    "releaseInput": "verification/shizuku-install/release-input.json",
    "autoScaleBridge": release_input["autoScaleBridge"],
    "installBridge": release_input["installBridge"],
    "runtimeDex": release_input["runtimeDex"],
    "runtimeAcceptanceComplete": install_acceptance["runtimeAcceptanceComplete"],
    "runtimeResult": install_acceptance["runtimeResult"],
    "remainingChecks": install_acceptance["remainingChecks"],
    "dryRun": args.dry_run,
    "fileCount": len(files),
    "uncompressedBytes": sum(item["bytes"] for item in selected),
    "adbDependencyFiles": sum(name.startswith("adb-tools/") for name in files),
    "ownedApkFixtures": sorted(name for name in files if name.endswith(".apk")),
    "ownedDexFiles": sorted(name for name in files if name.endswith(".dex")),
    "rawAdbRuntimeCapturesIncluded": False,
    "rawApkZipMemberReportsIncluded": False,
    "privateSigningOrAdbIdentityFilesIncluded": False,
    "files": selected,
}
if args.manifest:
    args.manifest.write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
if not args.dry_run:
    output.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for name, path in sorted(files.items()):
            archive.write(path, name)
    summary["output"] = str(output)
    summary["zipBytes"] = output.stat().st_size
print(json.dumps({key: value for key, value in summary.items() if key != "files"}, ensure_ascii=False, indent=2))

# AXML module verification

Observed the shared end-to-end skeleton fail 0/7 with NotImplementedException before implementation.

Run from the workspace root:

```powershell
& 'python.exe' work/apk-analysis/make_manifest_fixtures.py
dotnet run --file work/apk-analysis/manifest_smoke.cs -- work/apk-analysis/DiPlay-0.2.22-official.apk
```

The last run passed all 21 assertions. It covers the real APK identity, SDK and activity count; original-byte preservation; all activity configuration; strict byte idempotence; UTF-8/UTF-16 string pools; existing wrong metadata; missing/false resize attributes; aliases; retained unknown chunks; split detection and rejection; malformed/text/truncated input; and Chinese InvalidDataException for a duplicate application.

The duplicate-application test first reproduced an unexpected InvalidOperationException. Application-count validation then fixed it, followed by a green rerun.

`work/apk-analysis/manifest-smoke-results.txt` stores the last output. The produced manifest was parsed independently by Python and its Android attribute resource IDs were checked. Full evidence and scope: `work/apk-analysis/DiPlay-0.2.22-分屏改动证据报告.md`.

The module patches real activity nodes, leaving aliases to inherit the modified target ActivityInfo. It preserves package identity and original unknown chunks. It does not establish Android installability, device-specific multiwindow behavior, or APK signature validity; those require the APK packaging/signing integration and device tests.

After the parent wired the service and signing modules, the shared `Deepal.Toolbox.Tests` console suite was run again against the official APK and passed 7/7. It covers payload/package preservation, cancellation, input/output conflict safety, corrupt input, stable signer identity, and repeated-manifest byte equality.

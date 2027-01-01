# Security Policy

## Supported versions

During pre-1.0 development, only the latest stable release is supported.

## Reporting a vulnerability

Please open a private security advisory on GitHub or contact the maintainer privately. Do not publish exploit details before a fix is available.

## Security principles

- local-first processing
- no cloud STT
- no cloud LLM
- no analytics
- no telemetry
- audio copy, transcript and result only in the app's private storage and only until the voice note is closed; anything older than 24 hours is deleted the next time the app is opened
- fully offline-capable core app behavior
- network access only when the user taps: GitHub stable-release update checks and the download of a recognition model from a pinned revision
- SHA256 verification before APK install handoff and before a recognition model is used
- no background update polling or silent installation

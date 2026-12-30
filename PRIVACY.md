# DocStudio privacy notes (draft)

- DocStudio works primarily offline. Documents and edits are stored on the user's device.
- Printing via PC agent: the app sends the selected PDF to the user's own PC agent on the local network. The agent token stays on device and is sent only to that configured agent.
- Printing via relay (optional): when the user chooses relay upload, the PDF is uploaded to the configured relay for the selected shop. Relay is designed to delete job files after completion/cancel/expiry (target: within 24 hours).
- Direct IPP printing: the app sends the PDF directly to the printer IP/URL entered by the user.
- Office conversion: when used, the selected Office file is sent to the user's paired PC agent for conversion; converted PDF is returned to the app.
- No account is required for core local features. No analytics/crash SDK is configured by default in this codebase.

This draft should be reviewed before store release.

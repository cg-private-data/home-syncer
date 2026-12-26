# Release notes

## Unreleased — Remote actions

- Added PC-to-phone actions for opening HTTP(S) links, choosing a launchable phone app,
  sharing text, composing an SMS, and opening a file already in the Home Syncer Library.
- Added a phone-side review step and action notifications. SMS content is prefilled only;
  Home Syncer never sends a message automatically, and the installed-app list stays local.
- Added 24-hour action expiry, blocked-action retry, failure/status reporting, and removal
  of action payloads after completion, decline, expiry, or device revocation.
- Remote actions are typed handoffs only; arbitrary shell commands and code execution are
  not supported.

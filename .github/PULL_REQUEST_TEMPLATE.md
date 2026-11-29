<!-- One concern per PR. See CONTRIBUTING.md. -->

## What & why

Describe the change and the motivation. Link the issue (`Closes #…`).

## How verified

- [ ] Gate passed (`./gradlew prismCheck`)
- [ ] On-device checked (required for UI/behaviour changes) — describe what
- [ ] No success/normal UI state shown without the real backend result

## Scope / safety

- [ ] Diff is minimal; no unrelated reformatting
- [ ] Protected boundaries unchanged (`shared/`, `engine/`, `installer/`,
      public API, profile provisioning, clone/install kernel) — or a spec +
      reviewer sign-off is attached
- [ ] Licensing/attribution preserved
- [ ] User-facing behavior is documented or explained in the PR when relevant

## Release notes

Apply exactly one release note label before requesting review:

- `release: breaking`
- `release: feature`
- `release: fix`
- `release: improvement`
- `release: performance`
- `release: refactor`
- `release: docs`
- `release: build`
- `release: dependencies`
- `release: tests`
- `release: skip`

Use `release: skip` only when the PR should not appear in generated release notes.

## Notes for reviewers

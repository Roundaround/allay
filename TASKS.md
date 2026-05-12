# TASKS.md

The active task list for this repo lives in the consolidated workspace
doc at [`../claude-workdir/TASKS.md`](../claude-workdir/TASKS.md), which
covers Allay alongside Trove and the consumer mods so cross-repo
sequencing stays coherent in one place.

## Allay status snapshot (2026-05-12)

- **Phases 0–19** are mostly complete (`[x]`); see the workspace doc for
  the per-phase summary and the `[~]` partials still open.
- **Library-DSL redesign (A1–A6)** shipped to `main` 2026-05-12,
  seven commits ahead of `origin/main` (`88b3c91` → `33bbf0c`). SPEC
  text in §3.2 / §4 / §4.1 / §5.3.1 / §5.4.
- **Phase 20** (access wideners / transformers) is the largest
  outstanding feature gap; full design lives in the workspace doc.
- Other `[~]` items, grouped: cold-cache E2E (Phase 5), IDE writers /
  DevLogin sibling / per-variant siblings (Phase 6), game + library
  corpus scanning (Phase 8), patched-game-JAR invalidation (Phase 13),
  CI build/runClient/publish (Phase 18), CI JAR-content assertions
  (Phase 19).

## Out-of-scope (spec §1.2 + "Target game version")

Forbidden in any 26.1+ implementation; re-introducing any of these is a
regression: mappings selection / deobfuscation / remap tasks, `:mappings`
classifiers, per-mappings-namespace caches, multi-loader cross-compile in
a single Gradle project, MC versions older than 26.1.

## Roadmap

Informational only; not part of v1. Richer dev-world setup, cross-loader
mod library integration, Quilt-only consumer validation, in-house TOML
reader/writer to drop the `night-config` dep.

---
name: release
description: Cut a release - bump the version, tag main, push the tag and create the GitHub Release. Use only when asked to release or tag a version (for example "release v0.2.0").
---
Release procedure for Tracewell. The version comes from the request (for example 0.2.0). If none is given, ask. Versions follow semantic versioning and tags look like `v0.2.0`.

Pushing a tag and creating a GitHub Release are visible to others and hard to undo. Do every check and preparation yourself, then STOP and ask for an explicit go-ahead before the steps marked CONFIRM.

## 1. Pre-flight checks (stop if any fails)
- `git status` is clean and no unfinished work is on the current branch.
- The feature branch for this release is merged into `main` (check `git log main --oneline -10`).
- `git checkout main && git pull origin main`.
- The latest CI run on `main` is green: `gh run list --branch main --limit 3`.
- The tag does not exist yet: `git tag -l vX.Y.Z` and `git ls-remote --tags origin vX.Y.Z` both return nothing.
- Run the `verify` skill (build and tests) and report the result.
- README, `.env.example` and the "Current status" section of CLAUDE.md are up to date for this release.

## 2. Version bump (small PR, because main is protected)
- Create a branch `chore/release-X.Y.Z` from `main`.
- Set the release version in all Maven modules: `./mvnw versions:set -DnewVersion=X.Y.Z -DgenerateBackupPoms=false`.
- Set the same version in `frontend/package.json`.
- Commit as `Release vX.Y.Z`, push the branch, open a PR into `main`, wait for green CI.
- CONFIRM, then merge the PR (squash is fine).
- `git checkout main && git pull origin main`. The tag must go on this commit on `main`, never on the branch.

## 3. Tag and push (CONFIRM first)
- Show the commit that will be tagged (`git log -1 --oneline`) and the tag message, then ask for a go-ahead.
- `git tag -a vX.Y.Z -m "vX.Y.Z: <one-line summary of the release>"`
- `git push origin vX.Y.Z`
- Verify: `git branch --contains vX.Y.Z` lists `main`.

## 4. GitHub Release (CONFIRM first)
- Draft notes from `git log vPREVIOUS..vX.Y.Z --oneline` (PREVIOUS is the last tag, `git describe --tags --abbrev=0 vX.Y.Z^`). Group them under: Added, Changed, Fixed. Add a "Known limitations" line when relevant (for example, queued logs can be lost if the server crashes).
- Show the notes, then create the release as a pre-release while the version is below 1.0:
  `gh release create vX.Y.Z --title "vX.Y.Z" --notes-file <notes file> --prerelease`
- Optionally attach the built artifacts (backend JAR, Logback appender JAR) if they were built in this session.

## 5. Back to development
- Create a branch `chore/next-snapshot`, set the next version with `./mvnw versions:set -DnewVersion=<next minor>-SNAPSHOT -DgenerateBackupPoms=false` (for example 0.3.0-SNAPSHOT), set it in `frontend/package.json` as well, commit as `Start <next minor> development`, open a PR and merge it.
- Update CLAUDE.md: tick the finished phase, update "Current status" and the Decisions section.

## Rules
- Never move, delete or re-create a tag that has already been pushed. If a release has a problem, fix it on `main` and release the next patch version (X.Y.Z+1).
- Never tag a feature branch or an unmerged commit.
- Never force-push.
- Report at the end: the tag, the commit it points to, the release URL, and anything that was skipped.

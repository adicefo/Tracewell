---
name: pr-description
description: Write the pull request title and description for the current branch, and optionally open the PR. Use when asked to write, draft or create a PR description or open a pull request.
---
Write a pull request description for the current branch against `main`.

## 1. Gather facts
- `git status` (warn if there are uncommitted changes) and `git branch --show-current`.
- `git log main..HEAD --oneline` and `git diff main...HEAD --stat`, then read the diff for anything non-obvious.
- Read CLAUDE.md to see which phase this branch belongs to and which rules apply.
- Use what you know from this session: why it was done this way, options that were rejected, trade-offs, known gaps. Do not guess intent that was never discussed; leave it out.

## 2. Write the description
Title: imperative mood, under 70 characters, no trailing period (for example `Add error grouping by exception fingerprint`).

Body, in this order. Skip a section only if it truly does not apply.

```
## Summary
1-3 sentences: what this PR does and which phase of CLAUDE.md it belongs to.

## Why
The reason and the design decisions. Mention alternatives that were rejected and why.

## Changes
- Backend: ...
- Frontend: ...
- Database: new migrations (file names) and index changes
- Config / docs: ...

## How to test
Exact steps or commands a reviewer can run (for example `./mvnw verify`, a curl example, or UI steps).

## Risks and trade-offs
Known limitations, performance concerns, security-relevant behavior (project isolation, API keys), anything intentionally left out of scope.

## Checklist
- [ ] Tests added (happy path and failure path)
- [ ] `verify` passes locally
- [ ] Project isolation checked for any query on log_entries, api_keys or error_groups
- [ ] No secrets committed; `.env.example` updated if config changed
- [ ] CLAUDE.md updated (status, decisions)
```

Rules for the content:
- Only tick a checklist box if it was actually done in this session. If tests were not run, say so and leave the box unticked, or run the `verify` skill first.
- Do not claim behavior that is not in the diff. Do not invent test results, numbers or screenshots.
- Keep it short and concrete. No marketing language.
- For UI changes, add a line asking the author to attach a screenshot or GIF (do not make one up).

## 3. Deliver
- Show the title and body in the reply so the user can read and edit them.
- Opening the PR is visible to others: ask for a go-ahead first. If the user confirms, push the branch if needed (`git push -u origin <branch>`) and run `gh pr create --base main --title "<title>" --body-file <file>`, then report the PR URL.
- If the user only wanted the text, stop after showing it.

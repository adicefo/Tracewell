---
name: verify
description: Run the full backend and frontend checks (build and tests) and report results. Use before committing or when asked to verify the project.
---
Run from the repo root and report pass or fail for each step:
1. `./mvnw verify`
2. The frontend test command from CLAUDE.md (non-watch mode)
3. The frontend production build

If a step fails, show the first failing test and the likely cause. Do not change code unless asked.
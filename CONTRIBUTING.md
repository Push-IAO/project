# Contributing to Tomato

Thank you for contributing to Tomato! Please review these guidelines before opening an issue or pull request.

## Code of Conduct

Participation in this repository is governed by our [Code of Conduct](./CODE_OF_CONDUCT.md). Repository admins accept content reports at [pushpakmjaiswal@gmail.com](mailto:pushpakmjaiswal@gmail.com).

## Repository Layout

- `backend/` — Quarkus 4 (Java 25, Mandrel 25 native image) API, Redis Streams dispatch worker, SSE tracking, payments, and AI support.
- `keepalive-worker/` — Cloudflare Worker 10-minute cron pinging `/q/health/live`.
- `frontend/` — Optional SolidJS + Vite frontend.
- `.github/workflows/` — GitHub Actions CI/CD (unit tests, native Docker build, verification, Docker Hub push).

## Local Setup & Verification

1. Copy `.env.example` to `.env` and fill in local/test values (never commit `.env`).
2. Run backend unit tests with strict deprecation and unchecked checks:
   ```powershell
   cd backend
   .\mvnw.cmd test package -B '-Dmaven.compiler.showDeprecation=true' '-Dmaven.compiler.compilerArgs=-Xlint:unchecked'
   ```
3. Run live integration tests (requires Neon `test` branch + Redis/Valkey + Gemini API key):
   ```powershell
   cd backend
   .\mvnw.cmd test -B '-Dgroups=live' '-Dsurefire.excludedGroups='
   ```
4. Check the Cloudflare Worker script:
   ```powershell
   node --check keepalive-worker/src/index.js
   ```

## Pull Request Guidelines

- Create a focused branch off `main` and keep changes scoped.
- Follow the backend package conventions (`advice`, `config`, `controllers`, `dtos`, `entities`, `filter`, `repositories`, `service`, `utils`).
- Keep **zero deprecation warnings** and **zero unchecked warnings**.
- Update MicroProfile OpenAPI annotations (`@Operation`, `@APIResponses`, `@Parameter`, `@RequestBody`) and READMEs whenever endpoints, headers, or env vars change.
- Add or update unit/integration tests for behavior changes.
- Never commit secrets, tokens, `.env` files, or credentials.
- Use clear conventional commit messages (`feat(backend): ...`, `fix(ci): ...`, `docs: ...`).

## Reporting Bugs & Suggesting Features

Use the [issue templates](./.github/ISSUE_TEMPLATE/) (including the blank issue option) or report security vulnerabilities privately via [SECURITY.md](./SECURITY.md).

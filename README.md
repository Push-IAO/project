# Tomato

Real-time food delivery & dispatch system (blank project scaffolds ready for implementation).

## Project Structure

```text
.
├── backend/     # Quarkus 4 (Java 25, GraalVM native image) API, dispatch worker, SSE gateway (Render)
├── redis/       # Standalone Redis Docker service (Render)
├── frontend/    # SolidJS + Vite frontend (GitHub Pages via GitHub Actions)
├── .env.example # Shared environment variable template (Neon Postgres, Redis, Webhook, Eval flag)
└── .gitignore
```

## Planned Services & Hosting
- **Backend (`backend/`)**: Quarkus 4 native image built with GraalVM 25, deployed via Docker on Render.
- **Redis (`redis/`)**: Standalone Redis Docker service on Render.
- **Database**: PostgreSQL on **Neon** (to be connected via `DATABASE_URL`).
- **Frontend (`frontend/`)**: SolidJS app deployed to GitHub Pages via GitHub Actions.

## Notes
- For local **GraalVM native builds** on Windows when `JAVA_HOME` points to OpenJDK and `GRAALVM_HOME` points to GraalVM:
  ```powershell
  $env:JAVA_HOME = $env:GRAALVM_HOME
  cd backend
  .\mvnw.cmd package -Dnative -DskipTests
  ```
- OpenAPI docs will be served at `/docs`.

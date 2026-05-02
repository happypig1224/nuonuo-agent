# Contributing to nuonuo-agent

## Reporting Issues

- Security vulnerabilities must be reported privately via [SECURITY.md](SECURITY.md), not in public issues.
- Use the provided issue templates for bug reports and feature requests.

## Local Development

```bash
# Backend tests (Java 17 + Maven)
cd nuonuo-server && mvn test

# Frontend build (Node.js 20+)
cd nuonuo-h5 && npm ci && npm run build
```

## Branch Naming

- `feature/<short-desc>`
- `bugfix/<short-desc>`
- `hotfix/<short-desc>`
- `docs/<short-desc>`
- `refactor/<short-desc>`

## Commit Convention

Follow [Conventional Commits](https://www.conventionalcommits.org/):

```text
<type>(<scope>): <description>
```

Allowed types: `feat`, `fix`, `docs`, `style`, `refactor`, `perf`, `test`, `build`, `ci`, `chore`.

Note: Commits in this repository must also follow the timestamp governance rules in [AGENTS.md](AGENTS.md).

## Pull Request Checklist

- Keep each PR focused on a single concern.
- Sync with `main` and verify `mvn test` and `npm run build` pass locally.
- Do not commit secrets, `.env` files, or build artifacts.
- Update `CHANGELOG.md` or relevant docs when behavior changes.

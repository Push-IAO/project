# Security Policy

## Supported Versions

| Version | Supported |
| --- | --- |
| `main` (latest) | Yes |

## Reporting a Vulnerability

**Please do not report security vulnerabilities through public GitHub issues or pull requests.**

Send private vulnerability reports to:
- **Email**: [pushpakmjaiswal@gmail.com](mailto:pushpakmjaiswal@gmail.com)

Please include:
1. A clear description of the vulnerability and potential impact.
2. Steps to reproduce or a minimal proof of concept.
3. Affected endpoint, file, or commit SHA (if known).

You should receive an initial acknowledgment within **72 hours** and a remediation update as soon as the issue is triaged.

## Security Notes for Deployments

- Never commit `.env` files, JWT secrets, database passwords, Gemini API keys, or Docker Hub tokens.
- Keep **Render Key Value (`tomato-redis`)** private using the **Internal Key Value URL** (remove temporary `0.0.0.0/0` IP rules after local testing) and set `Maxmemory Policy` to `noeviction`.
- Always verify signed payment webhooks using `X-Signature` (HMAC-SHA256 over `<t>.<raw body>`) and rotate `JWT_SECRET` / `PAYMENT_WEBHOOK_SECRET` for non-eval production environments.
- Set `EVAL_MODE_ENABLED=false` outside automated evaluation environments.
- Tighten `CORS_ORIGINS` from `*` to your deployed frontend origin in production.

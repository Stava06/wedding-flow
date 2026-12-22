# Security policy

WeddingFlow is a portfolio project built to production standards. It has no production deployment
yet, and all data in this repository is synthetic.

## Reporting a vulnerability

Please report vulnerabilities **privately** through GitHub:
**Security → Report a vulnerability** on this repository
([private vulnerability reporting](https://docs.github.com/code-security/security-advisories/guidance-on-reporting-and-writing-information-about-vulnerabilities/privately-reporting-a-security-vulnerability)).
Don't open a public issue or pull request for a vulnerability.

Include what you found, how to reproduce it, and the impact you expect. You'll get an answer
within a week. Fixes land on `main`; there are no maintained release branches.

## Scope

In scope: the code in this repository (`backend/`, `web/`, `infra/`, `compose.yaml`) and its CI
workflows. Of particular interest: tenant isolation between weddings, authentication and the BFF
session, invitation and RSVP tokens, and anything that exposes personal data.

Out of scope: findings that need a compromised developer machine, the throwaway development values
in `.env.example` (deliberately public; the backend refuses to start with its token key unless
every active profile is `local` or `test`), and denial of service against a local development stack.

## How the project protects itself

- Secret scanning with push protection, Dependabot alerts and security updates, and CodeQL code
  scanning are enabled on the repository.
- Every change to `main` goes through a pull request that must pass CI; CI includes a dependency
  review that fails on new or updated dependencies with known high or critical vulnerabilities.
- Workflows run with a read-only token, and third-party actions are pinned to full commit SHAs.
- The threat model is in [docs/security/THREAT_MODEL.md](docs/security/THREAT_MODEL.md).

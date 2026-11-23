# Contributing

Thanks for your interest in improving **signature-jilter**!

## Build requirements

- **Java 17 or higher** — the project compiles to Java 17 bytecode. The
  build and the test suite are routinely run on Temurin JDK 21 (LTS), which
  is also the base of the provided Docker image; JDK 17 and 21 both work.
- **Maven 3.9+** (only for building).
- **Docker** (optional, for the container image).

## Build & test gate

The full build with tests:

```
mvn -B test -Djacoco.skip=true -Ddependency-check.skip=true -Dcyclonedx.skip=true -Dasciidoctor.skip=true
```

The skip flags disable the optional quality add-ons (coverage, SBOM,
dependency scan, docs) for a fast local gate — CI runs them.

**Rule: commits only with a green build.** A PR is only reviewable/mergeable
when `mvn -B test` passes with **0 failures, 0 errors**. New features and bug
fixes come with tests that prove them — the existing suite is the contract
that keeps the milter safe for production mail flows.

## Pull request flow

1. Fork / branch off `main` (branch names like `feat/…`, `fix/…` are
   appreciated, anything consistent works).
2. One logical change per PR; keep the diff focused (no drive-by reformatting
   of unrelated files).
3. Make sure the build gate above is green, including for any tests you
   touched.
4. Open a pull request against `main` describing WHAT changed and WHY, with
   the test numbers of your final gate run (`Tests run: N, Failures: 0,
   Errors: 0, Skipped: 0`).

## Project conventions

- Code and documentation are **English**; Javadoc explains the *why*, the code
  the *how*.
- Format follows the existing files (tabs in Java sources, cp-style imports,
  German-style long names are NOT used in identifiers — keep names in plain
  English).
- Formatting of text bodies in mails/logs is UTF-8.

## No secrets, no production data

- **Never commit secrets**: no passwords, LDAP credentials, API tokens,
  private keys or connection strings with credentials — not even in comments,
  test fixtures or example configs. Use placeholder values
  (`verysecret`, `dc1.example.com`) like the packaged
  `application.properties` does.
- **Never commit customer or production data**: no real template files,
  signatures, mail bodies, directory data or person names from any deployment.
  Tests and fixtures use synthetic data only.
- Example names in docs, configs and tests are **generic**: domains
  `example.com` and friends, template/person names such as `acme`,
  `sig`, `corporate`. Do not introduce names that allude to real
  organizations or their internal ticket numbers.

# Contributing to `pg`

Thank you for your interest in contributing to `pg`! This document provides guidelines for setting up your environment, validating changes, and submitting pull requests.

## Development Environment Setup

This project uses Gradle as its build system and requires **Java 17** (note: `pg-exporter` is compiled with `--release 8` under the JDK 17 toolchain to guarantee Java 8 runtime compatibility).

## Development Commands

* **Full build and verification (compile, tests, checkstyle):**
  ```bash
  ./gradlew build
  ```
* **Run unit and integration tests:**
  ```bash
  ./gradlew test
  ```
* **Run Checkstyle across main, test, and benchmark sources:**
  ```bash
  ./gradlew checkstyleMain checkstyleTest checkstyleBenchmark
  ```
* **Verify Javadoc generation:**
  ```bash
  ./gradlew javadoc
  ```
* **Verify JMH benchmark compilation:**
  ```bash
  ./gradlew compileBenchmarkJava
  ```
* **Generate JaCoCo test coverage reports:**
  ```bash
  ./gradlew test jacocoTestReport
  ```

## Testing Standards

We prioritize correctness, strict invariants, explicit specifications, and deterministic tests. Treat broken or disabled tests as high-priority technical debt.

* Always run `./gradlew build javadoc compileBenchmarkJava` locally and ensure everything passes before opening a PR.
* Write tests that verify observable contracts, edge cases, and failure boundaries—not just happy paths.
* Every bug fix should include a regression test that fails without the fix and passes with it.

## Documentation Standards

Documentation is part of the product and must stay accurate as code evolves.

* Keep document roles distinct:
  * **User docs** (`README.md`, `pg-io/README.md`) describe current behavior and usage.
  * **Architecture docs** (`docs/architecture/`) describe current internal design and complexity.
  * **Planning docs** (`docs/ROADMAP.md`) capture future vision and unimplemented work.
  * **Engineering conventions** (`AGENTS.md`, `CONTRIBUTING.md`) capture repository rules and workflows.
* Whenever documentation contradicts implementation, treat it as a bug and update the outdated side.
* Document all public APIs with valid Javadoc (verified via `./gradlew javadoc`).

## License & Dependency Policy

`pg` is distributed under the MIT License. Before introducing any new dependency, verify that its license is MIT-compatible, that it is actively maintained, and that it provides clear long-term value. Keep `pg-api` and `pg-exporter` free of third-party runtime dependencies.

## Pull Request Guidelines

1. Read `AGENTS.md` and relevant documentation in `docs/architecture/` before making architectural changes.
2. Keep `pg-api` core public interfaces strictly stable unless a breaking change has been explicitly discussed and approved.
3. Review open Pull Requests to avoid duplicating work.
4. Keep the repository clean—do not commit temporary files, patch/diff files, or scratch artifacts.
5. Provide a clear PR title and summary explaining what changed, why, and how it was verified.

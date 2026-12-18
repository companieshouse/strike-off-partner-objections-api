# strike-off-partner-objections-api

API service for processing strike-off objections and withdrawals submitted by partner organisations.

Incoming objections and withdrawals are validated, persisted to the appropriate MongoDB collections, and published to Kafka topics for downstream processing by the Objections Processor Service.

---
## Overview

The service is responsible for:

- Receiving strike-off objection and withdrawal requests from partner organisations
- Validating incoming payloads and request data
- Persisting requests to MongoDB
- Publishing events to Kafka for asynchronous downstream processing

---
## Related Services

- [strike-off-partner-objections-processor](https://github.com/companieshouse/strike-off-partner-objections-processor)

## Technology Stack
- Java 21
- Spring Boot
- Maven
- MongoDB
- Apache Kafka
---

## Requirements

To build the `strike-off-partner-objections-api`, you will need:
* [Git](https://git-scm.com/downloads)
* [Java 21](https://www.oracle.com/uk/java/technologies/downloads/#java21)
* [Maven](https://maven.apache.org/download.cgi)
* Internal Companies House core services

You will also need a REST client (e.g. Postman or Bruno) if you wish to interact with the `strike-off-partner-objections-api` service endpoints.

## Building and testing with Make

Run `make` from the repository root. **Building and packaging compile the tests but
do not run them** (`mvn package -DskipTests=true`). Run `make test` for a full
check before submitting changes. Integration tests use Testcontainers to start
MongoDB and Kafka, so Docker must be running.

| Command | What it does |
| --- | --- |
| `make`, `make all` or `make build` | Builds the application and copies `strike-off-partner-objections-api.jar` to the repository root. |
| `make test-unit` | Runs Maven tests excluding those tagged `integration-test`. |
| `make test-integration` | Runs only tests tagged `integration-test`. |
| `make test` | Runs the full suite and Maven verification checks with `mvn verify`. |
| `make clean` | Removes Maven output, the root JAR, release ZIPs, temporary build directories and `build.log`. |
| `make package version=1.2.3` | Builds the JAR and bundles it with `start.sh` and `routes.yaml` in `strike-off-partner-objections-api-1.2.3.zip`. Requires `zip`. |
| `make dist version=1.2.3` | Runs `clean`, `build` and `package` in order, producing both the root JAR and the ZIP. |
| `make sonar` | Runs SonarQube analysis with `mvn sonar:sonar`. |
| `make sonar-pr-analysis` | Runs SonarQube analysis with the `sonar-pr-analysis` Maven profile. |

Each test target runs `make clean` first. If you need the root JAR after testing,
run `make test && make build`. Both `build` and `package` set the project version
in `pom.xml` without a backup. The default is `unversioned`; replace `1.2.3`
above with the release version.

Concourse runs `make build test-unit` for pull requests and main branch analysis,
then `make build test-integration` in a separate job on the main branch.
Keeping tests out of `build` avoids running the unit suite twice.

## Sensitive response cache policy

Responses reaching the MVC interceptor chain for the following application route
families receive `Cache-Control: no-store` and `Pragma: no-cache`:

- `/company/{company_number}/strike-off-partner-objections` and all descendants
- `/company/{company_number}/strike-off-partner-objections-withdrawals` and all descendants
- The corresponding `/internal/company/{company_number}/...` route families

The mandatory cache interceptor runs before authentication and authorisation, so
the policy also covers creation responses, internal status updates and rejected
requests reaching that chain. Future endpoints within these route families
inherit the policy. No collection-list GET operations are added by this policy.
Health, readiness, liveness, monitoring and unrelated status routes are unchanged.

Errors produced before MVC invokes the interceptor chain, such as some routing
or unsupported-method errors, are outside this policy's guarantee. The headers
instruct compliant clients and intermediaries not to store future responses;
they do not purge previously cached content or force misconfigured caches to
comply. Infrastructure cache review and any required purge remain separate
rollout considerations for the security owner.

The Postman collection includes shared, route-scoped assertions for both exact
header values, including detection of duplicate headers, alongside its existing
request assertions. For manual acceptance, run the affected requests against the
normal gateway-facing URL to verify the headers visible to clients, covering
successful requests, validation errors, authentication/authorisation rejections
and internal updates. Health requests are excluded from these shared assertions.
Java tests and collection-script checks do not replace this live acceptance run.

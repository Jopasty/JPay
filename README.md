<p align="center">
  <img src="docs/readme/banner.png" alt="JPay: one integration, failover built in. Three merchants connect to JPay, which gets no answer from provider 1 and an approval from provider 2.">
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache%202.0-087A58" alt="License: Apache 2.0"></a>
  <img src="https://img.shields.io/badge/Java-25-0D2B22?logo=openjdk&logoColor=white" alt="Java 25">
  <img src="https://img.shields.io/badge/Spring%20Boot-4.1-0E9F73?logo=springboot&logoColor=white" alt="Spring Boot 4.1">
  <img src="https://img.shields.io/badge/PostgreSQL-17-4A63F0?logo=postgresql&logoColor=white" alt="PostgreSQL 17">
  <img src="https://img.shields.io/badge/Docker-Compose-0D2B22?logo=docker&logoColor=white" alt="Docker Compose">
</p>

<p align="center">
  <a href="#see-it-work">See it work</a> ·
  <a href="#four-roles">Roles</a> ·
  <a href="#how-routing-works">Routing</a> ·
  <a href="#architecture">Architecture</a> ·
  <a href="#quick-start">Quick start</a> ·
  <a href="#api">API</a> ·
  <a href="#status">Status</a>
</p>

**JPay sits between a shop and its payment providers.** The shop integrates once, with JPay. For every charge, JPay
picks a provider that accepts the currency, moves to the next one if the first doesn't answer, and records each attempt
so that staff can see what happened.

Without a layer like this, a shop tied to one provider stops earning whenever that provider goes down, and a shop with
several providers has to write the routing, failover and bookkeeping itself.

> [!NOTE]
> JPay is a university course project. Its Stripe and LiqPay providers are **mocks that answer by test card number**,
> so no real money moves. Don't enter real card details.

## See it work

A buyer pays 20 USD with a card that makes Stripe unavailable. LiqPay takes the same card, and the buyer never notices.

<p align="center">
  <img src="docs/readme/walkthrough.webp" alt="Walkthrough in five steps: a shop sends the buyer to JPay, the buyer pays by card, Stripe doesn't answer and LiqPay takes the same card, the shop delivers the order, and staff see both attempts." width="900">
</p>

The shop here is **Deep Stack Casino**, a play-money slot machine in [`casino/`](casino). It is a separate application
that knows JPay only through its HTTP API, like any real merchant.

## Four roles

<table>
<tr>
<td width="56%">
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/checkout-dark.webp">
  <img src="docs/readme/checkout-light.webp" alt="JPay's checkout page with the order on the left and the card form and test cards on the right">
</picture>
</td>
<td>

### Buyer

Pays on a page hosted by JPay. No account needed: the secret link is the permission to pay.

- Can try another card after a decline
- A double click on **Pay** can't charge twice
- The link expires after an hour

</td>
</tr>
<tr>
<td>
<img src="docs/readme/casino.webp" alt="The demo casino: a slot machine and a cashier that sells chips through JPay">
</td>
<td>

### Merchant

The shop's server. Opens payments with a secret API key and asks JPay how they ended.

- Sees only its own payments
- Has its own currency and list of providers
- The key is shown once; JPay stores only its hash

</td>
</tr>
<tr>
<td>
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/payments-dark.webp">
  <img src="docs/readme/payments-light.webp" alt="The operator's payments log with status filters, buyers, providers and payments that need attention">
</picture>
</td>
<td>

### Operator

Watches payments and sorts out the ones that got stuck.

- **Needs attention** lists payments a provider has held for over 30 minutes
- Records the provider's answer by hand, with a note
- Uploads receipts for AI to read and compares them with the payment

</td>
</tr>
<tr>
<td>
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/overview-dark.webp">
  <img src="docs/readme/overview-light.webp" alt="The admin overview: a map of merchants, JPay and providers, and two payments that need attention">
</picture>
</td>
<td>

### Administrator

Runs the platform, and can do everything an operator can.

- Refunds payments
- Manages merchants, API keys, provider order and staff accounts
- Sees every change in the audit log

</td>
</tr>
</table>

<details>
<summary><b>More screens</b>: a payment's route, a stuck payment, an AI-read document, the audit log</summary>
<br>

**The route of one payment.** Stripe was tried first and didn't answer, so LiqPay was chosen.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/failover-dark.webp">
  <img src="docs/readme/failover-light.webp" alt="Payment page with status, buyer, route through two providers, and both attempts">
</picture>

**A stuck payment.** The provider's notification was lost, so an operator records the answer.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/stuck-dark.webp">
  <img src="docs/readme/stuck-light.webp" alt="Payment page with a Resolve by hand form">
</picture>

**A payment document.** What the AI read from a photo of a bank confirmation (an example from the demo data).

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/document-dark.webp">
  <img src="docs/readme/document-light.webp" alt="Document page with total, shop, date, card and confidence">
</picture>

**The audit log.** Who did what, with which input, and how it ended. Card payments are logged without their details.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/audit-dark.webp">
  <img src="docs/readme/audit-light.webp" alt="Audit log with a refund, a resolved payment, a checkout payment and an opened checkout">
</picture>

</details>

## How routing works

JPay goes through the merchant's providers in priority order and skips those that don't accept the currency. What
happens next depends on the answer:

| The provider… | JPay… |
|---|---|
| approves | finishes the payment as `SUCCEEDED` |
| accepts it for processing | waits in `PROCESSING` for the provider's webhook |
| **doesn't answer** or returns an error | records a failed attempt and **tries the next provider** |
| declines the card | stops, tells the buyer why, and lets them use another card |

A decline doesn't move on to the next provider, because that answer came from the buyer's bank.

```mermaid
sequenceDiagram
    actor Buyer
    participant Shop as Shop's server
    participant JPay
    participant Stripe
    participant LiqPay

    Buyer->>Shop: Buy
    Shop->>JPay: POST /api/v1/checkout/sessions
    JPay-->>Shop: Payment link
    Shop-->>Buyer: Redirect to the link
    Buyer->>JPay: Card details
    JPay->>Stripe: Charge
    Stripe--xJPay: No answer
    Note over JPay: Attempt 1 failed, try the next provider
    JPay->>LiqPay: Charge the same card
    LiqPay-->>JPay: Approved
    JPay-->>Buyer: Payment complete, back to the shop
    Shop->>JPay: GET /api/v1/checkout/sessions/{id}
    JPay-->>Shop: SUCCEEDED
```

The shop asks JPay for the result instead of trusting the buyer's redirect, which can be forged.

Payments can only move along these arrows. Anything else is rejected with `409 Conflict`:

```mermaid
stateDiagram-v2
    direction LR
    [*] --> INITIATED
    INITIATED --> PROCESSING
    PROCESSING --> SUCCEEDED
    PROCESSING --> FAILED
    SUCCEEDED --> REFUNDED
    FAILED --> [*]
    REFUNDED --> [*]
```

## Architecture

JPay is a **modular monolith**: one Spring Boot application whose module boundaries are checked by
[Spring Modulith](https://spring.io/projects/spring-modulith) in a test, so a forbidden dependency breaks the build.

```mermaid
flowchart TB
    buyer([Buyer]) --> payments
    shop([Shop's server]) -- API key --> payments
    staff([Operator, administrator]) --> admin & payments & analysis

    subgraph JPay [JPay, one Spring Boot application]
        admin[<b>admin</b><br/>overview of the system]
        analysis[<b>analysis</b><br/>reads payment documents]
        scheduling[<b>scheduling</b><br/>background jobs]
        payments[<b>payments</b><br/>checkout, routing, merchants]
        webhooks[<b>webhooks</b><br/>provider events]
        notifications[<b>notifications</b><br/>status changes]
        security[<b>security</b><br/>accounts, JWT, API keys]
        audit[<b>audit</b><br/>who changed what]

        admin --> scheduling & payments & audit
        webhooks --> payments
        payments -. event .-> notifications
        payments --> security & audit
        security --> audit
    end

    payments --> providers([Stripe, LiqPay])
    analysis --> claude([Anthropic Claude])

    classDef core fill:#0E9F73,stroke:#087A58,color:#fff
    class payments core
    style JPay fill:transparent,stroke:#7A8D85
```

All modules share one PostgreSQL database. A `common` package holds error responses, log masking and OpenAPI setup.

A few decisions worth knowing:

- **Every attempt is recorded.** Each try at a provider is its own row with the result and the reason. Once a payment is
  settled, its attempts are read-only, even for an administrator.
- **Concurrent clicks are safe.** Paying locks the checkout row in the database, and manual resolution updates a payment
  only if it is still `PROCESSING`, so a late webhook and an operator can't overwrite each other.
- **Audit survives rollbacks.** `@AuditAction` on a method records the user, input, result or error in a separate
  transaction, so failed operations are logged too.
- **Jobs run once per cluster where it matters.** Daily summary, failed-payment sweep and provider health take a
  [ShedLock](https://github.com/lukas-krecan/ShedLock) lock in PostgreSQL, so a second instance skips them.

### Built with

| Area | Technologies |
|---|---|
| Core | Java 25, Spring Boot 4.1, Spring MVC, Spring Modulith 2.1, Maven |
| Data | PostgreSQL 17, Spring Data JPA, Hibernate |
| Security | Spring Security, JWT (jjwt), BCrypt, hashed API keys |
| Web pages | Thymeleaf, plain CSS and JavaScript, light and dark themes |
| AI | Spring AI 2.1 with Anthropic Claude |
| Operations | Docker Compose, Actuator, ShedLock, springdoc OpenAPI |
| Tests | JUnit, Mockito, Testcontainers, WireMock, Playwright |

## Quick start

You need **Docker** and **JDK 25**. Maven comes with the wrapper.

### Demo, with data for every case

Start the database, then JPay:

```bash
docker compose -f compose.dev.yaml up -d
```

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=demo
```

In another terminal, start the casino:

```bash
./mvnw -f casino/pom.xml spring-boot:run
```

| Open | Log in as |
|---|---|
| <http://localhost:8082>, the casino | No login. Buy chips and pay with a test card |
| <http://localhost:8080>, JPay | `operator` / `operator123` |
| <http://localhost:8080>, the admin panel | `admin` / `admin123` |

The database is rebuilt on every start, so feel free to break things.

**Test cards.** Any future expiry date and any 3-digit code work:

| Card | What happens |
|---|---|
| `4242 4242 4242 4242` | Payment succeeds |
| `4000 0000 0000 0119` | Stripe is down, JPay fails over to LiqPay (USD) |
| `4000 0000 0000 0002` | The bank declines the card |
| `4000 0000 0000 9995` | Not enough money |

### Full stack in Docker

This setup keeps its data and has no ready-made accounts. Only Docker is needed.

```bash
cp .env.example .env
```

Set `JPAY_DB_PASSWORD` and `JPAY_JWT_SECRET` (`openssl rand -hex 32`) in `.env`, then:

```bash
docker compose up -d --build
```

```bash
./jpay create-admin
```

To connect the casino, log in as the administrator, add a merchant with Stripe and LiqPay, and create its API key. Put
the key in `.env` as `CASINO_JPAY_API_KEY` and run `docker compose up -d casino`.

<details>
<summary><b>Settings</b></summary>
<br>

| Variable | What it does |
|---|---|
| `JPAY_DB_PASSWORD` | Database password. Required |
| `JPAY_JWT_SECRET` | Signs API tokens. Required. Outside Compose, override `jpay.jwt.secret`: its default is public |
| `JPAY_PUBLIC_URL` | The address buyers' browsers use for JPay. Default `http://localhost:8080` |
| `JPAY_PORT`, `CASINO_PORT` | Published ports. Default `8080` and `8082` |
| `JPAY_FORWARD_HEADERS` | Set to `framework` behind an HTTPS proxy or tunnel |
| `CASINO_JPAY_API_KEY` | The merchant key the casino uses |
| `ANTHROPIC_API_KEY` | Turns on AI document reading. Without it, uploads are saved for manual review |

</details>

## API

A shop needs two calls. Open a payment:

```bash
curl -X POST http://localhost:8080/api/v1/checkout/sessions \
  -H 'Authorization: Bearer jpay_sk_demoShopKey_2026_onlyForLocalDemos' \
  -H 'Content-Type: application/json' \
  -d '{
        "amount": 20.00,
        "currency": "USD",
        "merchantReference": "order-1042",
        "description": "500 chips",
        "returnUrl": "http://localhost:8082/return"
      }'
```

```jsonc
{
  "paymentId": "0ee7b5ca-5401-44aa-af4e-5bba2907490b",
  "status": "INITIATED",
  "url": "http://localhost:8080/pay/cs_…",   // send the buyer here
  "expiresAt": "2026-12-12T14:59:14Z",
  // …
}
```

Then read how it ended with `GET /api/v1/checkout/sessions/{paymentId}`. The merchant comes from the key, so a shop can
only take money for itself. The key above is the demo casino's and works only with the `demo` profile.

| Endpoint | Who | Purpose |
|---|---|---|
| `POST /api/v1/auth/login` | Staff | Get a JWT |
| `/api/v1/checkout/sessions` | Merchant | Open a payment, read its result |
| `/api/v1/payments`, `/api/v1/payments/{id}/attempts` | Staff | Payments and their attempts |
| `POST /api/v1/payments/{id}/resolution` | Staff | Record a provider's answer by hand |
| `/api/v1/merchants`, `/api/v1/providers` | Staff | Read; administrators can also change |
| `/api/v1/analyses` | Staff | Upload a payment document, read past results |
| `POST /api/v1/providers/{id}/webhook-events` | Admin | Simulate a provider's webhook |

Errors follow [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) Problem Details. The full reference is in Swagger UI at
`/swagger-ui.html` after you log in, and there is a Postman flow in [`collection.json`](collection.json) with
[`env.json`](env.json).

## Security

- **Cards:** the full number and security code exist only in memory during the charge. JPay stores the brand, last four
  digits, expiry date and name. A test checks that the number never reaches the database or the audit log.
- **Logs:** card numbers, IBANs, passwords, tokens and keys are masked before they are written.
- **Access:** API routes that aren't listed explicitly are for administrators only. Merchant keys open the checkout API
  and nothing else.
- **Accounts:** there are no default passwords outside the demo. New staff get a temporary password that they must
  change, and disabling an account ends its sessions at once.
- **Containers:** the apps run without root, with a read-only file system and no Linux capabilities.

## Tests

```bash
./mvnw verify
```

```bash
./mvnw -f casino/pom.xml test
```

More than 440 tests cover domain rules, module boundaries, every role's access, provider timeouts, and the pages in a
real browser. They start their own PostgreSQL, so Docker has to be running.

The linter checks the code of both apps in a few seconds. Its rules are in
[`config/checkstyle.xml`](config/checkstyle.xml):

```bash
./mvnw checkstyle:check
```

[CI](.github/workflows/ci.yml) runs the linter and all the tests on every pull request, and again before a release.

## Status

Working today: hosted checkout, routing by currency and priority, failover, refunds, manual resolution, admin panel,
audit, background jobs and AI document reading.

Not built yet:

- [ ] Real provider integrations. There is an HTTP client with timeouts (`jpay.providers.<id>.mode=http`), but it
      speaks a simplified protocol, not Stripe's or LiqPay's own API
- [ ] Signed provider webhooks. Until then only an administrator can send them
- [ ] Webhooks to merchants. Status changes are only logged, so shops ask for the result
- [ ] Automatic retries. Failed payments are queued, but nothing processes the queue
- [ ] Idempotency keys, circuit breakers, a double-entry ledger and reconciliation with providers

## Documentation

The detailed reports are in Ukrainian.

| Document | What's inside |
|---|---|
| [Demo guide](docs/DEMO.md) | Accounts, 16 prepared payments and a script for showing them |
| [Checkout](docs/CHECKOUT_REPORT.md) | The payment flow, merchant keys, card handling |
| [Roles and access](docs/REPORT.md) | Who can do what, accounts, the admin panel |
| [AI documents](docs/AI_REPORT.md) | How receipts are read and what happens when the model fails |
| [Background jobs](docs/SCHEDULING_REPORT.md) | Schedules, ShedLock, a run with two instances |
| [Audit](docs/AUDIT_REPORT.md) · [Actuator](docs/ACTUATOR_REPORT.md) · [Deployment](docs/DEPLOY_REPORT.md) · [Tests](docs/TEST_REPORT.md) | Operations and quality |
| [Original concept](JPay.md) | The first plan, including parts that aren't built |

## Contributing

Issues and pull requests are welcome. Run `./mvnw checkstyle:check verify` before you open one, and add a test for what you changed.

## Authors

[Rodion Shapoval](https://github.com/RodionShapoval5758) and [Vitalii Martynyshyn](https://github.com/S0rbex).

## License

[Apache License 2.0](LICENSE). Fonts, mascots and provider logos keep their own terms, listed in [NOTICE](NOTICE).

# Mail module

Mail for Capisco: IMAP mailboxes in, SMTP out, OAuth 2.0 for Microsoft 365 and Google, threading into the core's
conversations, sender identities and signatures. Jar: `capisco-mail-<version>.jar`, built only against the Capisco
module API. Administrator how-to with screenshots: `docs/mail-setup.md` in the Capisco repository.

| Contribution | Id | What it does |
|---|---|---|
| Inbound adapter | `imap` | reads one folder of a mailbox per account (TLS or STARTTLS, password or XOAUTH2); no POP3 |
| Outbox channel | `mail` | sends a queued mail with its identity's SMTP profile or the test transport, per recipient |
| Workflow trigger | `mail.received` | starts subscribed workflows for personal mail after it is stored |
| Workflow node | `mail.send` | answers a conversation: template text, identity, signature, recipients, files |
| Settings screens | `mail.*` | SMTP profiles, identities, signatures, OAuth connections, review, diagnostics; personal signature on the profile |

The module keeps its configuration and bookkeeping in the host's module record store and stores no secret values:
passwords and client secrets are variable references (`${NAME}`), OAuth tokens are sealed with the host's secret
encryption. Jakarta Mail and jsoup come from the host at runtime and are not bundled.

## Install

1. `./gradlew :mail:build` (or take the jar from a release); the jar is in `mail/build/libs/`.
2. Put it into Capisco's plugins folder (`java -Dloader.path=plugins/ -jar capisco-<version>.jar`), or start the
   backend with `-PmodulesDir=<this repo>/mail/build/libs`.
3. List the mail servers in the egress policy if they are private or local (`app.connectors.policy-json`).

The English texts of the screens and forms ship in the jar (`i18n/en/translation/mailModule.json`) and are loaded
into Capisco's language management like the core's own seed.

## Settings

Below `app.messaging.mail.` (environment variables `APP_MESSAGING_MAIL_...`):

| Setting | Default | Meaning |
|---|---|---|
| `max-message-bytes` | 26214400 | largest mail that is fetched; larger ones are recorded as refused |
| `max-parts` | 100 | most MIME parts of one mail |
| `max-depth` | 8 | deepest nesting of multiparts |
| `max-text-chars` | 400000 | longest text kept |
| `batch-size` | 50 | mails per poll; more waiting polls again at once |
| `timeout-seconds` | 30 | connect, read and write timeout |
| `plain-hosts` | none | hosts that may be used without TLS (a local test server only) |
| `trust-store`, `trust-store-password` | JVM trust | PEM or PKCS12 file with an internal certificate authority |
| `message-id-domain` | domain of the From address | right side of generated Message-IDs |
| `automatic-per-recipient-hour` | 3 | most automatic mails per identity and recipient within an hour |
| `oauth.redirect-uri` | the screen's own address | the return address registered with OAuth providers |
| `diagnostics-days` | 30 | how long diagnostics are kept |

## Accounts (inbound)

An account of adapter `imap` reads one folder. Fields: server, port, encryption (`tls`, `starttls`, `none`), user
name, login (`password` or `oauth`), password (variable reference), OAuth connection, folder, seconds between polls,
after intake (`keep`, `seen`, `move` with a target folder), whether unknown mail starts conversations, and the
domains that may answer without being participants. The host holds a lease per account (so per mailbox folder),
polls at the account's interval and backs off after failures. **Test** connects and lists the folders.

Intake, per poll:

1. Deliveries left from an interrupted run are finished first.
2. Mail above the UID cursor is fetched; each delivery is stored once under tenant, mailbox, folder, UIDVALIDITY
   and UID before the cursor moves. A changed UIDVALIDITY restarts the folder from the beginning; mail placed before
   is recognised by its content hash and not added again.
3. Each delivery is parsed under limits; HTML is reduced to basic formatting without images or other external
   content; files go to the core's attachment store as files of the entry.
4. Classification first: delivery reports (RFC 3464), automatic mail (`Auto-Submitted` other than `no`,
   `X-Autoreply`, `Precedence: auto_reply`, empty return path, mailer daemons) and bulk mail (`Precedence: bulk`,
   `List-Id`). Our own sent mail coming back is ignored.
5. Threading, in this order: a signed reply token in one of our Message-IDs, In-Reply-To, References from right to
   left, and the bracketed conversation reference in the subject last. Only conversations of the account's tenant
   and workspace count; the sender must be a participant or from a delegated domain. Conflicting header matches, a
   non-participant, a reply token of another mailbox, an unmatched report, a reused Message-ID with other content
   and unreadable mail go to the review queue. Automatic mail without a match is ignored; personal mail without a
   match starts a conversation if the account allows it.
6. The mail is appended (or starts a conversation) through the core; then `mail.received` fires for personal mail,
   with the delivery as idempotency key. Automatic and bulk mail never fire it, so they neither reopen nor answer.
7. With `seen` or `move`, the mail is marked or moved only after it is stored.

## Sending

- **SMTP profiles**: server, port, encryption, login (`password`, `oauth`, `none`), or transport `test` (kept in the
  module, shown in diagnostics, never delivered). Buttons: test connection, send test mail.
- **Identities**: workspace (and optionally a team), From, From name, Reply-To, profile, allowed domains for these
  addresses, and the conversation reference in the subject (on by default, can be switched off).
- **Signatures**: workspace default (can lock personal signatures), team rules (group name), personal signatures
  (profile page). Order: personal unless locked, then a team rule of a group of the sender, then the workspace
  default. Placeholders `{{user.name}}`, `{{user.email}}`, `{{user.username}}`, `{{identity.name}}`,
  `{{identity.from}}`, `{{conversation.reference}}`, `{{date}}`; Preview lists those without a value.

The node `mail.send` checks that the identity belongs to the workflow's workspace and the conversation to the
identity's workspace, picks the parent (the chosen entry or the latest received one), and writes the sent entry
and its outbox message in one transaction. The Message-ID (`<reference.nonce.token@domain>`) is fixed then and kept
over every retry; In-Reply-To is the parent's id and References the parent's chain plus the parent (at most 20,
keeping the root); without a parent id there is no invented one. Own mailboxes are never recipients. Automatic mail
carries `Auto-Submitted: auto-replied` (or `auto-generated`) and is throttled per recipient; an address whose last
mail was automatic gets no automatic mail until it writes in person.

The channel reports per recipient: accepted, deferred (4xx or not sent), rejected (5xx), and uncertain when the
connection breaks during the hand-over, so the outbox does not send it twice without a decision. A delivery report
later is matched to the sent message and recipient, kept with the sent record and written as an internal event of
the conversation.

## OAuth

OAuth connections (provider `microsoft`, `google` or `custom`) hold the client id, the client secret as a variable
reference, the tenant (Microsoft), the mailbox, and for `custom` the authorisation, token and revocation URLs and
scopes. **Connect** starts the authorisation code flow with PKCE and a single-use state bound to the administrator;
the provider returns to `/system/messaging/return/mail.oauth-connections`. Tokens are sealed; an access token is
renewed a minute before it expires; a refused renewal marks the connection as needing consent. **Disconnect**
revokes where the provider offers it and forgets the tokens. Every call to the provider goes through the egress
policy.

## Security notes

- Sockets connect only to the addresses the egress policy approved (no second DNS answer), with the library's
  fallback to unchecked sockets switched off. TLS checks the certificate chain and the host name; plain connections
  need the host in `plain-hosts`.
- Header values written by the module carry no line breaks; HTML from mail is cleaned again by the core.
- Diagnostics hold no bodies, tokens or passwords; raw mail is kept only until it is placed or decided in review.

## Demo with GreenMail

`demo/` runs GreenMail (Apache 2.0) as a local SMTP and IMAP server on loopback; see `demo/README.md`.

## Tests

`./gradlew :mail:test` runs the module's unit tests (parsing and limits, classification, threading, reply tokens,
signatures, the OAuth flow against a mock authorisation server, IMAP over TLS with certificate and host name checks
and XOAUTH2 against GreenMail). The integration project runs the round trip against the real core services and
GreenMail: mail in, conversation with file, answer with signature and headers, the customer's answer threading back,
the subject reference switch, absence notices, delivery reports, restarts without duplicates and a UIDVALIDITY
change.

## Layouts, HTML mail and the before-send hook

Outgoing mail can use an HTML layout per workspace (Messaging > Mail > Layouts) with a generated plain-text part;
signatures may be Markdown or simple HTML and are cleaned with an allow-list. A workflow on the trigger
`mail.before-send` may prepend or append blocks and set `{{hook.*}}` variables, e.g.:

```json
{"append": [{"format": "markdown", "content": "How did we do? [Rate this answer](https://example.test/survey)"}]}
```

If the workflow fails or takes longer than two seconds, the mail is sent unchanged. See the core guide
`docs/mail-setup.md`, section "Layouts and HTML mail".

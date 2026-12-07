# Mail demo with GreenMail

A local mail server for trying the mail module: GreenMail (Apache 2.0) with SMTP and IMAP on loopback. Mail sent
to it never leaves the machine; every address gets a mailbox when mail arrives for it.

1. Start it: `MAIL_DEMO_PASSWORD=<choose one> docker compose -f mail/demo/compose.yml up -d`. SMTP listens on
   `127.0.0.1:3025`, IMAP on `127.0.0.1:3143` (change with `MAIL_DEMO_SMTP_PORT` and `MAIL_DEMO_IMAP_PORT`). The
   mailbox `support@team.test` logs in as `support`.
2. Start Capisco with the mail module and allow the local server:
   - `APP_MESSAGING_MAIL_PLAIN_HOSTS=127.0.0.1` (GreenMail's test ports have no TLS),
   - `CONNECTOR_POLICY_JSON={"loopbackHosts":["127.0.0.1:3025","127.0.0.1:3143"]}`.
3. Under Environment values, store `MAIL_PASSWORD` with the password from step 1.
4. Messaging → Inbound accounts → New account, adapter Mailbox (IMAP): server `127.0.0.1`, port `3143`, encryption
   `none`, user `support`, password `${MAIL_PASSWORD}`, a workspace. **Test** lists the folder `INBOX`.
5. Messaging → Mail: an SMTP profile (server `127.0.0.1`, port `3025`, encryption `none`, login `none`), an
   identity `support@team.test` for the workspace, and a workspace signature.
6. Subscribe a workflow with the node **Send mail** to the trigger **Mail received**, then send a mail to
   `support@team.test` through `127.0.0.1:3025` (any mail client or `swaks`). It appears as a conversation, the
   workflow answers, and the answer lands in the sender's GreenMail mailbox, readable over IMAP.

Stop it with `docker compose -f mail/demo/compose.yml down`.

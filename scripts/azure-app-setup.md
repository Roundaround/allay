# Azure app setup for Allay's Microsoft authentication

**Prereq for [TASKS.md AL-034](../../claude-workdir/TASKS.md).** Allay's
`:allayLogin` task runs the OAuth 2.0 Device Authorization Grant flow against
Microsoft to sign the user into a real Mojang account (SPEC §5.12,
`AuthenticatedRunArgsProvider`). That flow needs an `application/client_id`
registered with Microsoft Entra ID; the resulting GUID is hard-coded into
`MicrosoftAuthClient.DEFAULT_CLIENT_ID` and ships with the plugin.

Until the registration exists and the constant is filled in, `:allayLogin`
fails loud:

```
> Task :allayLogin FAILED
MicrosoftAuthClient: no OAuth client_id configured. The Allay maintainer needs
to register an Azure app (scopes 'XboxLive.signin offline_access',
Device Code Flow, no redirect URI) and ship the GUID as
MicrosoftAuthClient.DEFAULT_CLIENT_ID. Until then, allayLogin cannot complete.
```

This is a one-time, ~10 minute maintainer-side step. The resulting GUID is
**public** — it ships in every distributed copy of Allay the same way Prism
Launcher's `client_id` ships in every Prism build. It is not a secret to
protect.

---

## Step 1 — Sign in to Microsoft Entra admin center

1. Go to <https://entra.microsoft.com> (formerly the Azure portal's "Azure
   Active Directory" pane; rebranded to Microsoft Entra ID).
2. Sign in with the Microsoft account you want to own the Allay app
   registration. Any free personal account works — no paid Azure
   subscription is needed for a public-client OAuth app.

> If the page redirects you to <https://portal.azure.com> instead, use the
> left rail's **Microsoft Entra ID** entry — same surface, different chrome.

## Step 2 — New app registration

1. Left rail: **Applications → App registrations**.
2. Top bar: **+ New registration**.
3. Fill the form:

| Field | Value |
|---|---|
| **Name** | `Allay Gradle Plugin` (or any human-readable label — only visible to you in this portal) |
| **Supported account types** | **Accounts in any organizational directory (Any Microsoft Entra ID tenant — Multitenant) and personal Microsoft accounts (e.g. Skype, Xbox)** |
| **Redirect URI** | *(leave blank — Device Code Flow doesn't use one)* |

The supported-account-types choice is load-bearing. Personal Microsoft
accounts are what Minecraft players sign in with; without that option the
token endpoint will reject every Allay user's sign-in attempt with
`AADSTS50020` ("user account from identity provider doesn't exist in
tenant").

4. Click **Register**.

You'll land on the new app's **Overview** page.

## Step 3 — Copy the client ID

On the Overview page, copy the **Application (client) ID** — a GUID
formatted like `12345678-1234-1234-1234-123456789abc`. This is what goes
into the Allay source.

## Step 4 — Enable the Device Code Flow

The Device Code Flow is a *public-client* flow (no `client_secret`). Microsoft
disables public flows by default; enable it explicitly:

1. Left rail of the app: **Manage → Authentication**.
2. Scroll to **Advanced settings** → **Allow public client flows**.
3. Toggle it to **Yes**.
4. Click **Save** at the top.

Without this, `:allayLogin`'s `/token` POST will fail with `AADSTS7000218`
("The request body must contain the following parameter: 'client_assertion'
or 'client_secret'").

## Step 5 — (Optional) Verify there are no API permissions to add

Left rail: **Manage → API permissions**. You should see the default
`User.Read` (Microsoft Graph). That's fine — the Xbox Live + Mojang chain
Allay runs doesn't go through Microsoft Graph. The `XboxLive.signin` and
`offline_access` scopes are requested at runtime via the OAuth `scope`
parameter; they don't need to be pre-declared in the portal.

You do **not** need to grant admin consent. You do **not** need to add the
Xbox Services API to the permissions list — it's a separate consumer flow.

## Step 6 — Paste the client ID into Allay

Open `plugin/src/main/java/me/roundaround/allay/auth/MicrosoftAuthClient.java`.
Find:

```java
public static final String DEFAULT_CLIENT_ID = "";
```

Replace the empty string with the GUID from step 3:

```java
public static final String DEFAULT_CLIENT_ID = "12345678-1234-1234-1234-123456789abc";
```

Commit:

```sh
git add plugin/src/main/java/me/roundaround/allay/auth/MicrosoftAuthClient.java
git commit -m "AL-034: ship Allay's Azure app client_id for OAuth login"
```

## Step 7 — Smoke-test end to end

From any Allay-using project:

```sh
./gradlew :plugin:publishToMavenLocal   # in allay/
./gradlew :allayLogin                   # in any consumer mod
```

You should see:

```
Allay: sign in to Minecraft

  1. Open https://www.microsoft.com/link in any browser
  2. Enter code:  ABCD-EFGH
  3. Sign in with your Microsoft account

Waiting for you to complete sign-in (this prompt expires in 15 minutes)...
```

Open the URL, enter the code, sign in with a real Microsoft account that
owns Minecraft. Within a few seconds the task should complete:

```
Signed in as Notch (UUID 069a79f444e94726a5befca90e38aaf5).
Credentials cached at C:\Users\you\.gradle\caches\allay\auth\credentials.json.
Use :runClientAuthenticated to launch the game with this account.
```

Sanity-check with `./gradlew :allayWhoami` and try
`./gradlew :runClientAuthenticated` against any consumer mod project.

---

## What NOT to do

- **Don't use the Mojang launcher's client_id** (`00000000402b5328`). That's
  the official launcher's identifier; using it from anywhere else is
  impersonation and a TOS violation.
- **Don't borrow Prism Launcher's client_id**
  (`0add8caf-2cc6-4546-b798-c3d171217dd9`) either. Same concern, and Prism
  could rotate or restrict their app at any time and break every Allay
  install.
- **Don't add a redirect URI.** The Device Code Flow signals "no redirect"
  by omitting the field; adding one (even `urn:ietf:wg:oauth:2.0:oob`) can
  push Microsoft to expect the authorization-code flow instead.
- **Don't enable the `Web` or `Single-page application` platform.** Only
  the public-client flow is needed; leave the **Platform configurations**
  section empty.
- **Don't generate a client secret.** Public-client flows don't use one;
  if you generate one you'll just have a string to manage.

## Common errors

| Error you see | Cause | Fix |
|---|---|---|
| `AADSTS7000218: client_assertion or client_secret missing` | "Allow public client flows" is **No** | Step 4 |
| `AADSTS50020: user from identity provider doesn't exist in tenant` | Account type doesn't include personal Microsoft accounts | Step 2 form, change Supported account types to multitenant + personal |
| `AADSTS50194: Application is not configured as a multi-tenant application` | Same as above on a slightly older portal | Same fix |
| `AADSTS650053: scope ... isn't valid` | Typo / wrong case in `XboxLive.signin` somewhere | Should not happen — Allay sets the scope; check `MicrosoftAuthClient.OAUTH_SCOPE` if you've edited it |
| `XSTS error 2148916233` ("Microsoft account has no Xbox Live profile") | The Microsoft account you signed in with has never logged into Xbox Live | Sign in once at <https://xbox.com> with that account, then retry |
| `Mojang account has no Minecraft profile` (HTTP 404 from `/minecraft/profile`) | The account owns no Minecraft license, or is a legacy non-migrated account | Buy the game, or run the Mojang migration |

## When to rotate the client_id

You shouldn't need to under normal circumstances. The client_id is public
and a public client can't leak credentials (there are no client credentials
to leak). Rotate only if:

- Microsoft revokes the app (you'd get an email + the next `:allayLogin` would
  fail with `AADSTS700016` "application not found in directory"). Register
  a new app per the steps above; ship the new GUID in an Allay patch
  release.
- You want to retire the current app for unrelated reasons (e.g. moving
  ownership to a different Microsoft account). Same procedure.

Existing users keep their cached credentials in
`{gradleUserHome}/caches/allay/auth/credentials.json` even across an
Allay update — but those credentials are bound to the old app's audience
claim, so a client_id rotation forces every user to re-run `:allayLogin`
once after the Allay update.

## Reference

- [Microsoft identity platform docs — Device Code Flow](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-device-code)
- [Prism Launcher's app registration guidance](https://github.com/PrismLauncher/PrismLauncher/wiki/Setting-up-Microsoft-authentication)
  — same conceptual flow, different downstream consumer
- [`MicrosoftAuthClient.java`](../plugin/src/main/java/me/roundaround/allay/auth/MicrosoftAuthClient.java)
  — the Allay-side implementation; class-level javadoc explains the
  XBL → XSTS → Mojang chain in detail
- SPEC §5.12 for the runtime contract Allay's auth surface implements

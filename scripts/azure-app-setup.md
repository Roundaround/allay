# Azure app setup for Allay's Microsoft authentication

Allay's `:allayLogin` task runs the OAuth 2.0 Device Authorization Grant
flow against Microsoft to sign the user into a real Mojang account
(SPEC §5.12, `AuthenticatedRunArgsProvider`). That flow needs an
`application/client_id` registered with Microsoft Entra ID; the GUID
is hard-coded into `MicrosoftAuthClient.DEFAULT_CLIENT_ID` and ships
with the plugin.

## Why Allay ships with Prism Launcher's client_id

The Microsoft → Xbox Live → XSTS chain works for any
correctly-configured Azure app. **The final hop to Mojang
(`POST https://api.minecraftservices.com/authentication/login_with_xbox`)
does not.** Some time in late 2024, Mojang tightened that endpoint to
only accept tokens issued for app registrations on a
Microsoft-maintained allowlist — the same list the official launcher
and a handful of grandfathered third-party launchers (Prism,
ATLauncher, MultiMC) already sit on. A fresh Azure app, even one with
every scope, redirect, and account-type box ticked correctly, gets:

```
HTTP 403 — { "errorMessage" :
  "Invalid app registration, see https://aka.ms/AppRegInfo for more
  information" }
```

at exactly that final POST. The allowlist is opaque, the application
form at <https://aka.ms/AppRegInfo> has no acknowledged turnaround
window, and there is no public process for getting on the list outside
that form. Several launcher projects ran into the same wall around the
same time (see the
[PrismLauncher issue tracker](https://github.com/PrismLauncher/PrismLauncher/issues?q=invalid+app+registration)
for the canonical retro).

Until that changes, Allay ships with **Prism Launcher's** grandfathered
GUID — `c36a9fb6-4f2a-41ff-90bd-ae7cc92031eb`, publicly visible in
[Prism's `CMakeLists.txt`](https://github.com/PrismLauncher/PrismLauncher/blob/develop/CMakeLists.txt)
— so a fresh `git clone` of Allay can run `./gradlew :allayLogin`
end-to-end without each contributor first registering an Azure app
that Mojang will not honor anyway. The same workaround is in common
use across the smaller-launcher community.

## Maintainer options

| Option | When to pick it | Action |
|---|---|---|
| **Ship Prism's GUID (current default)** | Allay is in dev / pre-publish, or no Microsoft exception is in hand | Nothing to do — it is the default. |
| **Apply for a Microsoft exception** | Allay is approaching a public release where impersonating Prism would be inappropriate | Register the app (steps below), submit <https://aka.ms/AppRegInfo>, wait. Allay's own (currently un-allowlisted) registration is `63b6b8ae-22cf-4daf-a0f8-86af239b6455` — kept as a comment on `MicrosoftAuthClient.DEFAULT_CLIENT_ID` and reused if/when the exception lands. |
| **Borrow another known-good launcher's GUID** | Prism rotates or pulls theirs and a replacement is needed immediately | ATLauncher and MultiMC are the usual candidates. Same operational caveat as Prism. |

**Publishing posture.** "Allay ships with Prism's GUID" is a
dev-ergonomics decision, not a long-term shipping decision. Anyone
distributing Allay-built mods broadly should treat the
maintainer-owned-app path as a precondition for cutting a public
release — and if the exception form is still backlogged at that point,
that should be a release blocker, not a thing to ship around.

---

## Registering Allay's own Azure app

The steps below register an Allay-owned app. They produce a working
GUID for the OAuth + XBL + XSTS portion of the chain immediately, but
the final `login_with_xbox` hop will return 403 until Microsoft
processes an exception (see above). Keep the resulting GUID in source
as a comment so it is ready to drop in when the exception lands.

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

## Step 6 — Park the client ID in source (do not swap the default yet)

Open `plugin/src/main/java/me/roundaround/allay/auth/MicrosoftAuthClient.java`.
The shipping default is Prism's GUID — leave it alone until Microsoft
has actually allowlisted the new app (Mojang's `login_with_xbox` will
return 403 otherwise; see the top of this doc). Park the new GUID in
the javadoc comment instead, replacing the placeholder that currently
records Allay's own un-allowlisted registration:

```java
/**
 * ...
 * <p>Allay's own (currently un-allowlisted) registration:
 * {@code 12345678-1234-1234-1234-123456789abc}. Swap back when
 * Microsoft processes an allowlist exception for the Allay app.
 */
public static final String DEFAULT_CLIENT_ID = "c36a9fb6-4f2a-41ff-90bd-ae7cc92031eb";
```

When the exception lands, swap the constant to the parked GUID and
remove the "swap back" line.

```sh
git add plugin/src/main/java/me/roundaround/allay/auth/MicrosoftAuthClient.java
git commit -m ": record Allay's Azure app client_id in javadoc"
```

## Step 7 — Smoke-test what you can

With the new GUID in source as a comment and `DEFAULT_CLIENT_ID`
still pointing at Prism's, end-to-end smoke is unchanged from the
shipping default — `:allayLogin` against any consumer mod is the
relevant test, and it should complete successfully because the GUID
on the wire is Prism's grandfathered ID. There is no useful smoke for
the parked GUID until Microsoft processes the exception.

If you want to confirm the parked GUID is at least getting through
the Microsoft + XBL + XSTS portion of the chain (useful sanity check
that the portal config is right), temporarily flip
`DEFAULT_CLIENT_ID` to the new GUID and run:

```sh
./gradlew :plugin:publishToMavenLocal   # in allay/
./gradlew :allayLogin                   # in any consumer mod
```

A correctly-configured Allay-owned app will get all the way to the
final `login_with_xbox` POST, then fail with the 403 above. Anything
earlier in the chain failing means the portal config is wrong — go
back to the relevant step.

Once verified, flip `DEFAULT_CLIENT_ID` back to Prism's so day-to-day
maintainer work is not broken by the 403.

---

## What NOT to do

- **Don't use the Mojang launcher's client_id** (`00000000402b5328`).
  That's the official launcher's identifier; using it from anywhere
  else is impersonation and a TOS violation distinct from the
  borrowing-Prism's-ID situation above (Prism's GUID is *theirs* to
  publish; the Mojang one is not).
- **Don't add a redirect URI.** The Device Code Flow signals "no
  redirect" by omitting the field; adding one (even
  `urn:ietf:wg:oauth:2.0:oob`) can push Microsoft to expect the
  authorization-code flow instead.
- **Don't enable the `Web` or `Single-page application` platform.**
  Only the public-client flow is needed; leave the **Platform
  configurations** section empty.
- **Don't generate a client secret.** Public-client flows don't use
  one; if you generate one you'll just have a string to manage.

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

The shipping default — Prism's GUID — should be rotated when one of:

- **Microsoft processes the Allay allowlist exception.** Swap
  `DEFAULT_CLIENT_ID` to Allay's own GUID (the one parked in the
  field's javadoc); ship in a patch release. This is the "we don't
  need to borrow Prism's anymore" path and is the preferred
  long-term resolution.
- **Prism rotates or pulls their GUID and `:allayLogin` starts
  failing with `AADSTS700016` ("application not found in
  directory") for every Allay user.** Swap to another grandfathered
  third-party launcher's published GUID (ATLauncher / MultiMC) as
  an emergency replacement, ship in a patch release, and
  re-evaluate the exception application.
- **Allay moves to a maintainer-owned app for any other reason**
  (governance, ownership transfer, etc.). Register per the steps
  above; flip the constant.

Existing users keep their cached credentials at
`{gradleUserHome}/caches/allay/auth/credentials.json` across Allay
updates, but those credentials are bound to the old app's audience
claim — a client_id rotation forces every user to re-run
`:allayLogin` once after the update.

## Reference

- [Microsoft identity platform docs — Device Code Flow](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-device-code)
- [Prism Launcher's app registration guidance](https://github.com/PrismLauncher/PrismLauncher/wiki/Setting-up-Microsoft-authentication)
  — same conceptual flow, different downstream consumer
- [`MicrosoftAuthClient.java`](../plugin/src/main/java/me/roundaround/allay/auth/MicrosoftAuthClient.java)
  — the Allay-side implementation; class-level javadoc explains the
  XBL → XSTS → Mojang chain in detail
- SPEC §5.12 for the runtime contract Allay's auth surface implements

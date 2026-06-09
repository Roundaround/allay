# Azure app setup for Allay's Microsoft authentication

Allay's `:allayLogin` task runs the OAuth 2.0 Device Authorization Grant
flow against Microsoft to sign the user into a real Mojang account via
`AuthenticatedRunArgsProvider`. That flow needs an
`application/client_id` registered with Microsoft Entra ID; the GUID
is hard-coded into `MicrosoftAuthClient.DEFAULT_CLIENT_ID` and ships
with the plugin.

## Allay ships with its own allowlisted client_id

The Microsoft → Xbox Live → XSTS chain works for any
correctly-configured Azure app. **The final hop to Mojang
(`POST https://api.minecraftservices.com/authentication/login_with_xbox`)
does not.** Some time in late 2024, Mojang tightened that endpoint to
only accept tokens issued for app registrations on a
Microsoft-maintained allowlist — the same list the official launcher
and a handful of grandfathered third-party launchers (Prism,
ATLauncher, MultiMC) already sit on. An Azure app that is *not* on the
list, even one with every scope, redirect, and account-type box ticked
correctly, gets:

```
HTTP 403 — { "errorMessage" :
  "Invalid app registration, see https://aka.ms/AppRegInfo for more
  information" }
```

at exactly that final POST.

**Allay's own app is now on that allowlist.** Microsoft approved the
Allay registration — GUID `63b6b8ae-22cf-4daf-a0f8-86af239b6455`,
submitted via <https://aka.ms/AppRegInfo> — so that GUID is the
shipping value of `MicrosoftAuthClient.DEFAULT_CLIENT_ID`. A fresh
`git clone` of Allay can run `./gradlew :allayLogin` end-to-end with no
per-contributor setup and no impersonation of another project's app.

> **History.** Before the exception landed, Allay shipped **Prism
> Launcher's** grandfathered GUID — `c36a9fb6-4f2a-41ff-90bd-ae7cc92031eb`,
> publicly visible in
> [Prism's `CMakeLists.txt`](https://github.com/PrismLauncher/PrismLauncher/blob/develop/CMakeLists.txt)
> — as a dev-ergonomics stopgap, because a self-registered app would
> 403 at the final hop. That borrow is no longer needed. Anyone who ran
> `:allayLogin` under the old default has cached credentials bound to
> Prism's app audience and must re-run `:allayLogin` once after updating
> — see [When to rotate the client_id](#when-to-rotate-the-client_id).

## Publishing posture

Because the shipping `client_id` is now the Allay-owned, Mojang-allowlisted
app, there is no longer a borrowed-identity caveat blocking a public
release. Distributing Allay-built mods broadly is fine on the current
default. The maintainer-owned-app path is the steady state, not a
pre-release task list item.

---

## Registering Allay's own Azure app

The steps below document how the Allay-owned app was registered. They are
kept for audit, for an ownership transfer, or for a from-scratch
re-registration if the app is ever lost. Following them produces a working
GUID for the OAuth + XBL + XSTS portion of the chain immediately; the final
`login_with_xbox` hop additionally requires the Microsoft allowlist
exception (see above), which the current Allay app already holds. A *new*
registration would 403 at that hop until Microsoft processes its own
exception via <https://aka.ms/AppRegInfo>.

---

## Step 1 — Sign in to Microsoft Entra admin center

1. Go to <https://entra.microsoft.com> (formerly the Azure portal's "Azure
   Active Directory" pane; rebranded to Microsoft Entra ID).
2. Sign in with the Microsoft account that owns the Allay app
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
into the Allay source. For the live app it is
`63b6b8ae-22cf-4daf-a0f8-86af239b6455`.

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

## Step 6 — Set the client ID in source

Open `plugin/src/main/java/me/roundaround/allay/auth/MicrosoftAuthClient.java`
and set `DEFAULT_CLIENT_ID` to the registered GUID:

```java
/**
 * The default OAuth client_id Allay ships: the Allay-owned Azure app
 * registration, which Microsoft has allowlisted for Mojang's
 * login_with_xbox endpoint. ...
 */
public static final String DEFAULT_CLIENT_ID = "63b6b8ae-22cf-4daf-a0f8-86af239b6455";
```

For a re-registration (a different GUID), this is the one line that
changes — `RunConfigConfigurator` and `AuthenticatedRunArgsProvider` read
the constant by name. Note that any user with cached credentials bound to
the previous app must re-run `:allayLogin` once (see the rotation section).

```sh
git add plugin/src/main/java/me/roundaround/allay/auth/MicrosoftAuthClient.java
git commit -m "Update Allay's Azure app client_id"
```

## Step 7 — Smoke-test the full flow

With the live (allowlisted) GUID in `DEFAULT_CLIENT_ID`, the full chain
should complete end-to-end:

```sh
./gradlew :plugin:publishToMavenLocal   # in allay/
./gradlew :allayLogin                   # in any consumer mod
```

A correctly-configured, allowlisted app gets all the way through the final
`login_with_xbox` POST and persists credentials. If the chain fails *before*
that POST, the portal config is wrong — go back to the relevant step. If it
reaches the final POST and returns the 403 "Invalid app registration" error,
the GUID on the wire is not on Mojang's allowlist (e.g. a fresh
re-registration whose exception hasn't been processed yet).

---

## What NOT to do

- **Don't use the Mojang launcher's client_id** (`00000000402b5328`).
  That's the official launcher's identifier; using it from anywhere
  else is impersonation and a TOS violation. Allay has its own
  allowlisted app — there is no reason to reach for someone else's.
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
| `HTTP 403 "Invalid app registration"` (from `login_with_xbox`) | The `client_id` on the wire isn't on Mojang's allowlist | Confirm `DEFAULT_CLIENT_ID` is the allowlisted Allay GUID; a fresh re-registration needs its own <https://aka.ms/AppRegInfo> exception |
| `AADSTS7000218: client_assertion or client_secret missing` | "Allow public client flows" is **No** | Step 4 |
| `AADSTS50020: user from identity provider doesn't exist in tenant` | Account type doesn't include personal Microsoft accounts | Step 2 form, change Supported account types to multitenant + personal |
| `AADSTS50194: Application is not configured as a multi-tenant application` | Same as above on a slightly older portal | Same fix |
| `AADSTS650053: scope ... isn't valid` | Typo / wrong case in `XboxLive.signin` somewhere | Should not happen — Allay sets the scope; check `MicrosoftAuthClient.OAUTH_SCOPE` if you've edited it |
| `XSTS error 2148916233` ("Microsoft account has no Xbox Live profile") | The Microsoft account you signed in with has never logged into Xbox Live | Sign in once at <https://xbox.com> with that account, then retry |
| `Mojang account has no Minecraft profile` (HTTP 404 from `/minecraft/profile`) | The account owns no Minecraft license, or is a legacy non-migrated account | Buy the game, or run the Mojang migration |

## When to rotate the client_id

The shipping default — Allay's own allowlisted GUID — should be rotated
when one of:

- **Allay's app is pulled, suspended, or ownership is transferred.**
  Register a replacement per the steps above (and, if it's a brand-new
  registration, file the <https://aka.ms/AppRegInfo> exception), then swap
  `DEFAULT_CLIENT_ID` and ship in a patch release.
- **The app falls off the allowlist** and `:allayLogin` starts returning
  the 403 "Invalid app registration" error for every user. As an emergency
  stopgap a grandfathered third-party launcher's *published* GUID
  (Prism / ATLauncher / MultiMC) restores logins immediately — the same
  borrow Allay used pre-approval — while the Allay app's allowlist status
  is sorted out. Treat it as temporary and revert once the Allay app works.

Existing users keep their cached credentials at
`{gradleUserHome}/caches/allay/auth/credentials.json` across Allay
updates, but those credentials are bound to the old app's audience
claim — a client_id rotation forces every user to re-run
`:allayLogin` once after the update. (This is the same migration the
Prism → Allay-owned switch already triggered for early adopters.)

## Reference

- [Microsoft identity platform docs — Device Code Flow](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-device-code)
- [Prism Launcher's app registration guidance](https://github.com/PrismLauncher/PrismLauncher/wiki/Setting-up-Microsoft-authentication)
  — same conceptual flow, different downstream consumer
- [`MicrosoftAuthClient.java`](../plugin/src/main/java/me/roundaround/allay/auth/MicrosoftAuthClient.java)
  — the Allay-side implementation; class-level javadoc explains the
  XBL → XSTS → Mojang chain in detail
- [`AuthenticatedRunArgsProvider.java`](../plugin/src/main/java/me/roundaround/allay/auth/AuthenticatedRunArgsProvider.java)
  — the run-args provider that substitutes real credentials at launch time

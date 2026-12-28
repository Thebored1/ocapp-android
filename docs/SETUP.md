# Setup guide

The app works on its own with an OpenCode Go key and a search key, both entered in **Settings**. Everything here is optional.

Build settings go in a `.env` file in the repository root (or in `local.properties`). Both are gitignored: never commit them.

| Name | Used for |
|---|---|
| `SUPABASE_URL` | Sync. `https://<project-ref>.supabase.co` |
| `SUPABASE_ANON_KEY` | Sync. The project's public (anon) key |
| `SUPABASE_ACCESS_TOKEN` | Only `scripts/deploy-tasks.sh`. A personal access token; revoke it when you're done |
| `TASKS_SECRET` | Scheduled tasks. The deploy script creates it on first run |
| `RELAY_URL` | A relay server that lets a web client reach the phone. This repository doesn't include one; leave it unset |

Only `SUPABASE_URL`, `SUPABASE_ANON_KEY` and `RELAY_URL` are built into the app. **Never put a service-role key in the app.**

## Phone tools (Termux)

1. Install [Termux](https://termux.dev) from F-Droid or its GitHub releases.
2. In ocapp, open **Settings → Termux bridge**, copy the install command and run it in Termux. You can read [the script](../scripts/termux/install.sh) first.
3. Approve pairing when ocapp opens, then allow ocapp to run commands in Termux.
4. To let the agent reach your Downloads and photos, run `termux-setup-storage` in Termux.

If Android keeps stopping the bridge, set Termux's battery use to *Unrestricted* and lock it in the recent apps screen.

If you fork this repository, change the bridge address in `TermuxLauncher.kt`, `SettingsScreen.kt` and `scripts/termux/install.sh` to your fork. Otherwise your app will fetch the bridge from here.

## Sync (Supabase)

1. Create a Supabase project. The free plan is enough.
2. Apply the files in `supabase/migrations/` in order, with `supabase db push` or the SQL editor.
3. Under **Authentication → URL Configuration**, add `dev.ocapp://auth` to the redirect URLs.
4. Put `SUPABASE_URL` and `SUPABASE_ANON_KEY` in `.env`, then rebuild the app.
5. Create an account in **Settings → Account & sync**. If the project is only for you, turn off new sign-ups afterwards.

Row Level Security limits each account to its own rows. API keys are synced as plain JSON in `user_keys`, so anyone with admin access to the project can read them.

## Scheduled tasks

Tasks run in a Supabase Edge Function, so they work while the phone is off. Set up sync first. You also need Node.js.

```bash
scripts/deploy-tasks.sh
```

The script applies the tasks migration, builds the agent core as WebAssembly, deploys the function and adds a cron job that checks every minute. You can run it again safely.

## Link desktop

**Settings → Link desktop** signs in a companion desktop app by QR code. That app isn't published. The phone's side needs the `link-desktop` function:

```bash
supabase functions deploy link-desktop --no-verify-jwt
```

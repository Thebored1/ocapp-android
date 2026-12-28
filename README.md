<p align="center">
  <img src="docs/images/hero.png" alt="ocapp: an AI agent for Android that researches the web and works on your phone" width="100%">
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B-EE6018?style=flat-square&logo=android&logoColor=white" alt="Android 8.0 or newer">
  <img src="https://img.shields.io/badge/Kotlin-Multiplatform-EE6018?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin Multiplatform">
  <img src="https://img.shields.io/badge/UI-Compose-EE6018?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Compose">
  <a href="https://github.com/Thebored1/ocapp-android/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/Thebored1/ocapp-android/ci.yml?branch=main&style=flat-square&label=build" alt="Build status"></a>
</p>

**ocapp** is a native Android chat app built around an agent. Ask a question and it searches the web, reads the pages and cites them. Connect it to Termux and it can also run commands and work with the files on your phone.

You bring your own keys: models come from an [OpenCode Go](https://opencode.ai) subscription, and web search from TinyFish, Tavily or Brave.

## Screens

<table>
  <tr>
    <td width="33%"><img src="docs/images/answer.png" alt="An answer with linked sources"></td>
    <td width="33%"><img src="docs/images/deep-research.png" alt="Deep research with three sub-agents running"></td>
    <td width="33%"><img src="docs/images/phone-tools.png" alt="A spreadsheet made on the phone"></td>
  </tr>
  <tr>
    <td align="center"><b>Cited answers</b><br>Claims link to the page they came from</td>
    <td align="center"><b>Deep research</b><br>Sub-agents read in parallel, live</td>
    <td align="center"><b>Work on the phone</b><br>Runs scripts and hands you the file</td>
  </tr>
  <tr>
    <td><img src="docs/images/memory.png" alt="Memory, grouped by topic"></td>
    <td><img src="docs/images/search.png" alt="Search across all chats"></td>
    <td><img src="docs/images/models.png" alt="Choosing models, with prices"></td>
  </tr>
  <tr>
    <td align="center"><b>Memory</b><br>Topics you can read and edit</td>
    <td align="center"><b>Search</b><br>Across every chat</td>
    <td align="center"><b>Models</b><br>Pick yours, with prices</td>
  </tr>
</table>

<details>
<summary><b>Light theme</b></summary>
<br>
<p>
  <img src="docs/images/home-light.png" alt="Home screen, light theme" width="32%">
  <img src="docs/images/answer-light.png" alt="An answer, light theme" width="32%">
</p>
</details>

<sub>Screenshots are rendered from the app's own UI code with made-up demo data.</sub>

## What it does

- **Research with sources.** Searches the web, news and academic papers, reads pages and PDFs, and links what it cites.
- **Deep research.** A lead model plans and writes while sub-agents do the reading. Tap *Answer now* to stop early and get an answer from what it has so far.
- **Phone tools.** Shell commands, reading and editing files, search and file sharing, through a small bridge in Termux.
- **Memory.** Keeps a profile and topics across chats. Everything is editable, and a private chat neither reads nor saves it.
- **Scheduled tasks.** "Every morning at 7, check for new papers on…" runs on your own server and posts into the chat.
- **Branching chats.** Edit a question, regenerate an answer or fork a chat without losing the original.
- **Attachments and export.** Send images, PDFs and text files; save a chat as Markdown or PDF.
- **Built for bad connections.** An interrupted answer waits for the network and carries on.
- **Sync, if you want it.** Uses your own Supabase project. Without one, chats stay on the phone.

## Get started

### Install the APK

Download the latest APK from [Releases](https://github.com/Thebored1/ocapp-android/releases/latest) and open it on a phone running Android 8.0 or newer. Then open **Settings** in the app and add your OpenCode Go key and a search key. That is all you need for chat and research.

The released APK has no server behind it, so chats stay on your phone. For sync and scheduled tasks, build the app with your own Supabase project.

### Build it yourself

You need JDK 21 and the Android SDK (platform 36). Gradle comes with the wrapper.

```bash
git clone https://github.com/Thebored1/ocapp-android.git
cd ocapp-android
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew :androidApp:installRelease
```

Use the release build for everyday use: Compose is much slower in debug builds. Your build is signed with your own local key, so uninstall the released APK before installing it (this deletes the chats on the phone).

**Optional extras**, all covered in the [setup guide](docs/SETUP.md):

| Extra | Needs |
|---|---|
| Running commands on the phone | [Termux](https://termux.dev) and the bridge |
| Sync across devices | A Supabase project |
| Scheduled tasks | The same project, plus one deploy script |

## Privacy and safety

- **Keys** are encrypted on the phone with the Android Keystore. If you turn on sync, they are also stored in your Supabase project as plain JSON, readable by you and anyone who administers that project.
- **No analytics.** Your messages go to the model provider, and searches go to the search provider you chose.
- **Phone tools do not ask before each action.** Once you pair Termux, the agent can run commands and change files there, including shared storage if Termux has access to it. Some dangerous commands and private paths are blocked, but that is not a sandbox. Pair it only if you are comfortable with that.
- **The bridge** listens only on the phone itself and needs a pairing token. It updates itself from this repository each time the app starts it.

## How it's built

```
androidApp/   The Android app: screens, services, encrypted key storage, Termux launcher
ui/           Compose UI: theme, chat, message rendering, memory
shared/       The agent core: agent loop, model client, tools, memory, sync
taskrunner/   The same core compiled to WebAssembly, for scheduled tasks
supabase/     Database schema and Edge Functions for sync and tasks
scripts/      Task deployment and the Termux bridge
```

```bash
./gradlew :shared:jvmTest                      # core tests
./gradlew :androidApp:recordPaparazziDebug     # re-render the screens, no phone needed
```

## Credits

The home screen shows *The Concert* (1623) by Gerrit van Honthorst, from the National Gallery of Art's open access collection. Type is set in Inter and JetBrains Mono. See [third-party notices](THIRD_PARTY_NOTICES.md).

ocapp is an independent project and is not affiliated with OpenCode, Supabase or Termux.

## Licence

[MIT](LICENSE). The bundled fonts keep their own licence; see the [third-party notices](THIRD_PARTY_NOTICES.md).

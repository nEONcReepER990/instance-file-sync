# Instance File Sync

**Instance File Sync** is a client-side Fabric mod for **Minecraft 26.3 and 26.4** (**Fabric Loader 0.20.1**, **Java 25**) that backs up and synchronizes user-selected files and folders from a Minecraft instance to **Google Drive**, keeping them in sync across multiple devices logged into the same Google account.

---

## Features

- **Flexible File Selection**: Sync `config/`, `options.txt`, `servers.dat`, `resourcepacks/`, `shaderpacks/`, `saves/`, or any custom files/folders inside your Minecraft instance via an interactive **File Picker** or glob filters. The picker and the **Excluded Globs** setting use the same list. Existing **Excluded Globs** entries (paths and glob patterns) show as excluded in the picker, and unchecking an item in the picker adds that path to **Excluded Globs**. The picker list scrolls with the mouse wheel and with the ▲/▼ buttons.
- **Google Drive Sync & Custom Destination**: Uses Google OAuth 2.0 (Desktop PKCE) and lets you browse/create and choose where synced files are stored on your Google Drive (defaulting to `MinecraftSync/<profile>`).
- **After-Launch, On-Exit & Manual Sync**:
  - **After-Launch**: Downloads changed or new cloud files into the staging folder after Minecraft starts. It does not block launch and does not upload. Uploads run on exit or with the **Sync** button.
  - **In-Game Menu Button**: Adds a **Sync** button (with live percentage progress in the hover tooltip) and **⚙ Sync Manager** button directly on the Title Screen and Pause Menu.
  - **On-Exit**: Automatically uploads modified files when closing Minecraft.
- **Staging Folder (`.instance-sync`)**: Downloads never overwrite your instance files. New cloud files, cloud updates, and cloud-newer conflicts are written to `<instance>/.instance-sync/<relative-path>`. The old local file stays as it is. Quit the game, then copy the staged file into the instance to apply it. **Sync Manager → Staged Files...** lists staged files, marks each as New or Changed, and has **Apply** and **Apply All** buttons. It backs up the old file before it overwrites. The staged copy is removed on the next sync after you apply it.
- **Safe Conflict Resolution**: Uses 3-way state tracking (`manifest.json` + local `sync-state.json`) with **newest-timestamp-wins** conflict resolution.
- **No duplicate uploads**: Files are only uploaded when their content changed. If identical content already exists at another path in the same Drive profile, the mod copies the Drive file instead of uploading the bytes again.
- **404 Recovery**: If the cloud `manifest.json` points to a Drive file that no longer exists (HTTP 404), the mod drops that stale entry and continues. A missing copy source falls back to a normal upload. A missing download is skipped with a clear message. The cloud manifest is also saved when a sync fails partway, and the error names the file that failed.
- **Local Backups & Restore**: Deletes caused by a cloud deletion are backed up first under `<instance>/config/instance-file-sync/backups/`. Restore any snapshot from **Sync Manager → Local Backups**.
- **Safe-Mode Deletions**: Missing local files are downloaded back into the staging folder rather than deleted from Google Drive. Files are only removed from the cloud when explicitly deleted in **Sync Manager → Cloud Files**.
- **Per-Launch Sync Logs**: One log file per game launch in `<instance>/.instance-sync/logs/`, named `yyyy-MM-dd-N.log`. Set **Max Sync Log Files** in settings to keep 0 (off) to 50 logs (default 10). The oldest log is deleted first.
- **Instance-Local Storage**: OAuth tokens (`credentials.json`), settings, sync state, and backups are stored locally inside `<instance>/config/instance-file-sync/` and are hard-excluded from syncing. The `.instance-sync` staging folder is also hard-excluded.

---

## Requirements

- **Minecraft**: `26.3` or `26.4`
- **Fabric Loader**: `0.20.1` or newer
- **Java**: `25`
- **Dependencies**:
  - [Fabric API](https://modrinth.com/mod/fabric-api) (the build for your Minecraft version: `0.170.0+26.3` for 26.3, `0.170.1+26.4.1` for 26.4)
  - [YetAnotherConfigLib (YACL)](https://modrinth.com/mod/yacl) (`3.9.12` build for your Minecraft version: `3.9.12+26.3-fabric` or `3.9.12+26.4-fabric`)
  - *(Optional)* [Mod Menu](https://modrinth.com/mod/modmenu)

---

## Setup & Usage

See [SETUP_GUIDE.md](SETUP_GUIDE.md) for step-by-step instructions on configuring Google Cloud OAuth, installing the mod, and syncing across multiple devices.

---

## Building from Source

```powershell
.\gradlew.bat test build
```

The compiled mod JAR is output to `build/libs/instance-file-sync-<version>.jar`.

---

## License

MIT — see [LICENSE](LICENSE).

# Instance File Sync — Step-by-Step Setup Guide

This guide walks you through everything needed to sync Minecraft instance files (`config/`, `options.txt`, `servers.dat`, saves, resource packs, etc.) to Google Drive and across multiple devices using **Minecraft 26.3 or 26.4** and **Fabric Loader 0.20.1**.

---

## Step 1: Set Up Google Cloud OAuth (One-Time Setup)

> Skip this step if you already have a Google Cloud Desktop OAuth Client ID with the **Google Drive API** enabled and your account added under **Test users** (or the app published).

1. Go to [Google Cloud Console](https://console.cloud.google.com/) and sign in.
2. Create a **New Project** (e.g., `Minecraft Instance Sync`) and select it.
3. Enable the Drive API:
   - Open **APIs & Services → Library**.
   - Search for **Google Drive API**, click it, and click **Enable**.
4. Configure the OAuth Consent Screen:
   - Open **Google Auth Platform → Overview** (or **APIs & Services → OAuth consent screen**).
   - Set **App name** (e.g., `Instance File Sync`), **User support email**, and **Developer contact email**.
   - Choose **External** user type.
5. Configure Data Access (Scopes):
   - Go to **Google Auth Platform → Data Access** and click **Add or remove scopes**.
   - Add `https://www.googleapis.com/auth/drive.file` and `https://www.googleapis.com/auth/userinfo.email`, then click **Update** and **Save**.
6. Add yourself as a Test User (for personal/multi-device use):
   - Go to **Google Auth Platform → Audience**.
   - Under **Test users**, click **+ Add users** and add the Gmail/Google account(s) you will use on your devices.
   - *(Optional for public distribution)*: To let anyone log in without adding them as Test Users, switch Publishing status to **In production** and complete Google's verification for the `https://www.googleapis.com/auth/drive.file` scope.
7. Create OAuth Credentials:
   - Go to **Google Auth Platform → Clients** (or **APIs & Services → Credentials**).
   - Click **+ Create Credentials → OAuth client ID**.
   - Select **Application type: Desktop app** (do **not** choose Web application — **Desktop app** automatically allows `http://127.0.0.1:<port>/callback` loopback redirects without registering redirect URIs manually).
   - Name it `Minecraft Mod` and click **Create**.
   - Copy both the **Client ID** and the **Client secret** (Desktop app clients normally require both during token exchange).

---

## Step 2: Install the Mod on Device A

1. Ensure your Minecraft instance uses:
   - **Minecraft**: `26.3` or `26.4`
   - **Fabric Loader**: `0.20.1`
   - **Java**: `25`
2. Place these mods into your instance's `mods/` folder:
   - **Fabric API** (the build for your Minecraft version: `0.170.0+26.3` for 26.3, `0.170.1+26.4.1` for 26.4)
   - **YetAnotherConfigLib (YACL)** (the build for your Minecraft version: `3.9.12+26.3-fabric` for 26.3, `3.9.12+26.4-fabric` for 26.4)
   - `instance-file-sync-1.0.1.jar` (from `build/libs/instance-file-sync-1.0.1.jar`)
   - *(Optional)* **Mod Menu**
3. Launch Minecraft.

---

## Step 3: Connect Google Drive & Choose Files (Device A)

1. On the Minecraft Title Screen, click the **⚙** button next to **Sync** in the top-right corner to open the **Instance File Sync Manager**.
2. *(If using your own OAuth Client ID/Secret)*:
   - Click **Settings (YACL)** → **Google Drive & OAuth**.
   - Paste your **Google OAuth Client ID (Override)** and **Google OAuth Client Secret (Optional)** (include the Client Secret if Google gave you one).
   - Click **Save Changes**, then **Back** to return to the Sync Manager.
3. Click **Connect Google Drive**:
   - Your browser will open Google's sign-in page.
   - On Google's consent screen, make sure to **check the box** for *"See, edit, create, and delete only the specific Google Drive files you use with this app"* before clicking **Continue**.
   - When you see *"Instance File Sync Connected!"*, close the browser tab and return to Minecraft.
4. Choose where files go on Google Drive:
   - Click **Choose Drive Folder...**.
   - Either click **Use Default** (creates/uses `MinecraftSync/Default` automatically on your first sync) or use **Create Folder** / navigate and click **Select This Folder**.
5. Choose which instance files to sync:
   - Click **Choose Files...**.
   - Check the files/folders you want (by default `config`, `options.txt`, and `servers.dat` are selected) and click **Save**.
   - To leave out one file or folder inside an included folder, open that folder and uncheck the item. It shows `[ ] (excluded)`. The picker saves that path in **Excluded Globs**, so only that item is left out of sync. Click it again to include it. If you include an item inside an excluded folder, the mod removes the exclusion on that parent folder, so other items in that folder are included again too.
   - The picker and **Excluded Globs** use the same list. Entries you added by hand in **Excluded Globs** show as `[ ] (excluded)` in the picker. This includes glob patterns such as `*.log`, which match files by name. When you include an item that a glob pattern excludes, the mod removes that glob pattern from **Excluded Globs**.
   - Use the mouse wheel or the ▲/▼ buttons to scroll the file list.
6. Click **Sync Now** to upload your initial files to Google Drive.

---

## Step 4: Set Up Device B (Second PC / Laptop)

1. Install **Minecraft 26.3 or 26.4**, **Fabric Loader 0.20.1**, **Fabric API**, **YACL**, and `instance-file-sync-1.0.1.jar` on Device B.
2. Launch Minecraft and open **⚙** → **Sync Manager**.
3. If you used a custom Client ID/Secret on Device A, enter the **exact same Client ID/Secret** in **Settings (YACL) → Google Drive & OAuth** on Device B.
4. Click **Connect Google Drive**, log in with the **same Google account**, and **check the Google Drive permission box** on the consent screen before clicking **Continue**.
5. Click **Choose Drive Folder...** and select the **exact same folder** you chose on Device A (or click **Use Default** if you used the default on Device A).
6. If you added extra folders/files in **Choose Files...** on Device A (beyond the default `config`, `options.txt`, and `servers.dat`), select those same paths in **Choose Files...** on Device B as well.
7. Click **Sync Now** — Device B will download all synced files from Google Drive into `<instance>/.instance-sync`. Copy the files from there into the instance after you quit the game.

---

## Step 5: Daily Usage

- **After-Launch Auto-Sync**: Every time you start Minecraft, the mod starts a background download sync with Google Drive after the game has launched. It does not block launch and does not upload files. Changed or new cloud files go to the staging folder. Uploads run on exit or with the **Sync** button.
- **Manual Sync Button**: Click **Sync** directly on the Title Screen or Pause Menu at any time to sync immediately.
- **On-Exit Auto-Sync**: When you close Minecraft cleanly, any modified tracked files are uploaded to Google Drive.
- **Staging Folder (`.instance-sync`)**: The mod never overwrites your instance files with downloads. New cloud files, cloud updates, and cloud-newer conflicts are saved to `<instance>/.instance-sync/<relative-path>`. To apply staged files, quit Minecraft, open **Sync Manager → Staged Files...**, and click **Apply** on a file or **Apply All**. The screen marks each file as New or Changed. The old local file is backed up first. Restart Minecraft to load the applied files. The staged copy is removed on the next sync after the local file matches the cloud file. You can also open the folder with **Sync Manager → Open Sync Folder (.instance-sync)** and copy files by hand.
- **Safe Deletions**: Deleting a file on one device won't accidentally wipe it from Google Drive; missing files are downloaded back into the staging folder unless explicitly removed in **Sync Manager → Cloud Files**.
- **Local Backups**: When a cloud deletion removes a local file, the old local copy is saved in `<instance>/config/instance-file-sync/backups/` first and can be restored from **Sync Manager → Local Backups**.
- **Sync Logs**: Each game launch writes one log file to `<instance>/.instance-sync/logs/`, named `yyyy-MM-dd-N.log` (for example `2026-12-20-1.log`). Logs record each sync, its file messages, and errors. Change **Max Sync Log Files** in Settings to keep 0 (off) to 50 logs (default 10); the oldest log is deleted first.

## Troubleshooting

- **Error names a file, for example `Failed on 'config/x.json': ...`**: The text after the colon is the Google Drive error. Fix the cause (network, permissions, or Drive state), then click **Sync** again. Changes made before the failure are kept in the cloud manifest.
- **HTTP 404 (File not found) on a cloud file**: The cloud `manifest.json` pointed to a Drive file that no longer exists. The mod now drops the stale entry on its own and continues the sync. For a missing copy source, it uploads the file again. For a missing download, it skips that file and logs `Dropped stale cloud entry (file missing in Google Drive): <path>`. If you still see a 404 for a file you did not delete, check **Sync Manager → Cloud Files** and remove the stale entry, then sync again.
- **Where are the logs?**: Open `<instance>/.instance-sync/logs/` in your file explorer. Open the newest `yyyy-MM-dd-N.log` file to see the last sync result and errors.

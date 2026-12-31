# DocReader (Android)

An Android document reader that extracts text from **PDF**, **EPUB**, and plain-text documents and reads them aloud in the background with **lock-screen media controls**, **saved reading progress**, **0.5x–3.0x speed control**, **-15s / +15s skip buttons**, and a **TTS voice picker**.

## Build an Installable APK via GitHub Actions (No Android Studio Required)

1. Create a new repository on [GitHub](https://github.com/new) (public or private).
2. Extract this zip and upload all files (including the hidden `.github/workflows/build-apk.yml` folder) to the repository.
   - *Tip:* If uploading via the GitHub web UI, drag and drop the contents of the `DocReader/` folder, or push via Git:
     ```bash
     git init
     git add .
     git commit -m "Initial DocReader project"
     git branch -M main
     git remote add origin https://github.com/<your-username>/<your-repo>.git
     git push -u origin main
     ```
3. Open the **Actions** tab in your GitHub repository and wait ~2–3 minutes for the **Build Android Debug APK** workflow to finish.
4. Tap the completed workflow run, scroll to **Artifacts**, and download `app-debug.apk` directly to your Android phone.
5. Open `app-debug.apk` on your phone (enable **Install unknown apps** for your browser/file manager if prompted).

## Build Locally in Android Studio

1. Open the extracted `DocReader` folder in Android Studio.
2. Let Gradle sync.
3. Connect your Android phone with **USB Debugging** enabled and click **Run**, or choose **Build > Build Bundle(s) / APK(s) > Build APK(s)**.

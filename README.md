# Eva Voice Assistant — Android Kotlin + Termux + GitHub Actions

Complete Kotlin + Jetpack Compose Android project for **Eva (Ева)**, built so you can compile `app-debug.apk` cleanly in the cloud via **GitHub Actions** from **Termux** without needing Android Studio installed.

## 1. Cloud APK Build (Termux + GitHub Actions)
1. Download `eva-android-studio-kotlin.zip` from the web app (**Schedule & Android** tab).
2. Extract inside a new folder in Termux and push to a new GitHub repository:
   ```bash
   mkdir eva-android && cd eva-android
   unzip ~/downloads/eva-android-studio-kotlin.zip
   git init
   git add .
   git commit -m "Initial Eva Kotlin Android project"
   git branch -M main
   git remote add origin https://github.com/YOUR_USER/eva-android.git
   git push -u origin main
   ```
3. Open your GitHub repository → **Actions** tab → **Build Eva Debug APK** → download `app-debug.apk` from Artifacts (~2–3 minutes) and install on your phone.

## 2. Keeping Your Gemini API Key Safe

### Option A (Recommended — Termux Backend `.env`)
Your key stays safely inside Termux and is **never compiled into the APK**:
```bash
cd termux-backend
cp .env.example .env
# Edit .env and put GEMINI_API_KEY=...
npm install
npm start
```
In the Android app, default mode is **Termux (.env)** pointing to `http://127.0.0.1:3000/api/eva/chat`.

### Option B (Pure Standalone APK)
- Either open **Settings** inside the Eva Android app and switch to **Standalone**, or
- Add `GEMINI_API_KEY` in GitHub Repo → **Settings → Secrets and variables → Actions** before running the workflow.

# Report: setup screen, download, Open Folder, icon (zip: VScoderoid-beta-main.zip, Dec 21 2026)

Pichla zip: VScoderoid-beta-main.zip (icon fix wala). Ye naya zip uske upar bana hai.
NOTE: Ye sab sirf developer side par check hua (download engine ek local server par, JS Chromium mock par). Phone par abhi test NAHI hua.

## 1. APK icon (file manager / installer)
- Problem: file manager aur installer APK ka icon adaptive-icon (XML) se padhte hain, jo kai apps nahi dikha pate, isliye logo nahi dikhta tha.
- Fix: `application` icon ab ek full-colour PNG (`mipmap/ic_apk`, aapka blue logo) hai. Home screen par `MainActivity` ka adaptive icon hi rehta hai (bina white box).
- Files: AndroidManifest.xml, res/mipmap-*/ic_apk.png

## 2. Setup screen
- Problem: pehle "Storage access" ke bina setup shuru nahi hota tha; text baar-baar badalta tha (apt ki lines); "Choose workspace folder" button beech me tha.
- Fix: naya `SetupScreen` (logo, naam, bada percentage 0.1% tak, patli bar, "Step 2 of 6 - Downloading Debian", ek detail line). Package/apt lines screen par nahi aati, sirf log me jaati hain.
- Detail line: "18.4 MB of 39.2 MB - 3.2 MB/s - about 12 s left".
- Files: SetupScreen.kt, SetupManager.kt, MainActivity.kt

## 3. Setup bina permission ke
- All files access ab setup me nahi maanga jaata. Setup aur IDE app ki apni storage se chalte hain (default folder `files/projects/Workspace`).
- Permission pehli baar "Open Folder" dabane par maangi jaati hai.

## 4. Download: slow / cut network
- Bytes sirf `.part` file me jodte hain, sirf wahi jo sach me aaye. Slow network par download chalta rehta hai.
- Network toote to error nahi: "Waiting for network", phir usi byte se resume (Range + If-Range/ETag), app band karke kholne par bhi.
- Connection beech me band ho jaye (server ne chup-chap khatam kar diya) to size compare karke pata chalta hai aur resume hota hai (pehle ye corrupt file banata tha).
- SHA-256 mismatch par hi file hatke dobara shuru (max 3 baar).
- Test (local server): 3 baar connection beech me kata -> resume, final SHA sahi; adhuri file se resume sahi; kharab adhuri file -> saaf restart.
- File: Downloader.kt

## 5. Setup ke dauraan app band ho jaana
- Karan (anumaan): setup Activity ke andar ek thread me chalta tha, background me jaate hi (picker kholte hi) Android process maar sakta tha.
- Fix: setup ab foreground service (`SetupService`) me chalta hai, notification me percentage. "Choose workspace folder" button setup se hata diya.
- NOTE: asli karan phone par confirm nahi hua.

## 6. Open Folder
- IDE ka "Open Folder" box (jo poora Debian dikhata tha) pakad kar apna dialog dikhta hai: "Where is the folder?" - In the app's storage / Cancel / On the device.
- On the device: Android ka system folder picker, chuna hua folder /workspace banta hai (IDE restart hota hai, terminal band hote hain).
- In the app's storage: sirf aapke project folders ki list + "New folder". Debian aur engine files kabhi nahi dikhti.
- Dono me debugger, terminal, compiler, toolchain chalte hain (same /workspace).
- Open File ka box abhi badla nahi hai.
- Files: MainActivity.kt, Inject.kt (OPEN_FOLDER_JS), WorkspaceStore.kt

## 7. Default folder
- `/storage/emulated/0/.Vscoderoid-Pro` + `.nomedia` (permission milne ke baad). Delete karne par IDE chalte waqt 2 second me aur app kholne par dobara ban jaata hai. Koi message nahi dikhta.

## Abhi tak phone par check nahi hua
- Open Folder dialog pakadna asli VS Code me (box ka title "Open Folder" hona chahiye)
- Setup service, notification, percentage
- Icon file manager / installer me

## Build fix (2nd zip)
- Problem: Termux build fail: `SetupScreen.kt:44:75 Unresolved reference 'ctx'`.
- Karan: helper `text()` me constructor ka `ctx` use kiya tha, jo us function me nahi milta.
- Fix: `TextView(context)`. Baaki files dobara padhkar check ki, aur koi aisi galti nahi mili.
- NOTE: mere paas Android SDK nahi hai, isliye asli compile phone par hi hota hai.
